//! End-to-end encryption. The relay only ever sees opaque mailbox ids and
//! padded ciphertext; it cannot tell who is in a circle, who sent a message,
//! what type it is, or where anyone is.
//!
//! * Each device has an Ed25519 signing key (identity) and an X25519 key
//!   (for receiving sealed key-rotation messages).
//! * Each circle has a random 32-byte key per epoch. Messages are signed by
//!   the sender, then encrypted with XChaCha20-Poly1305 under a key derived
//!   from the circle key. When someone leaves, the circle moves to a new epoch
//!   and the new key is sealed individually to each remaining member.

use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};
use hkdf::Hkdf;
use rand::rngs::OsRng;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use x25519_dalek::{PublicKey as XPublic, StaticSecret};
use zeroize::{Zeroize, ZeroizeOnDrop};

use crate::error::OrbitError;

const WIRE_VERSION: u8 = 1;
/// Ciphertexts are padded up to one of these sizes so message type and
/// length leak nothing (a check-in looks like a location update).
const PAD_BUCKETS: [usize; 4] = [256, 1024, 4096, 16384];

#[derive(Clone, Serialize, Deserialize, Zeroize, ZeroizeOnDrop)]
pub struct Identity {
    sign_seed: [u8; 32],
    dh_secret: [u8; 32],
}

impl Identity {
    pub fn generate() -> Self {
        let mut sign_seed = [0u8; 32];
        let mut dh_secret = [0u8; 32];
        OsRng.fill_bytes(&mut sign_seed);
        OsRng.fill_bytes(&mut dh_secret);
        Self { sign_seed, dh_secret }
    }

    fn signing(&self) -> SigningKey {
        SigningKey::from_bytes(&self.sign_seed)
    }

    pub fn public_id(&self) -> String {
        hex(self.signing().verifying_key().as_bytes())
    }

    pub fn dh_public(&self) -> [u8; 32] {
        XPublic::from(&StaticSecret::from(self.dh_secret)).to_bytes()
    }

    pub fn sign(&self, msg: &[u8]) -> [u8; 64] {
        self.signing().sign(msg).to_bytes()
    }

    /// Mailbox where sealed messages addressed to this device are delivered.
    pub fn inbox_id(&self) -> String {
        inbox_id_for(&self.dh_public())
    }

    pub fn open_sealed(&self, sealed: &[u8]) -> Result<Vec<u8>, OrbitError> {
        if sealed.len() < 32 + 24 {
            return Err(OrbitError::Crypto("sealed box too short".into()));
        }
        let eph = XPublic::from(<[u8; 32]>::try_from(&sealed[..32]).unwrap());
        let shared = StaticSecret::from(self.dh_secret).diffie_hellman(&eph);
        let key = derive(shared.as_bytes(), b"orbit seal v1");
        let nonce = XNonce::from_slice(&sealed[32..56]);
        XChaCha20Poly1305::new((&key).into())
            .decrypt(nonce, Payload { msg: &sealed[56..], aad: &sealed[..32] })
            .map_err(|_| OrbitError::Crypto("cannot open sealed box".into()))
    }
}

pub fn inbox_id_for(dh_public: &[u8; 32]) -> String {
    let mut h = Sha256::new();
    h.update(b"orbit inbox v1");
    h.update(dh_public);
    hex(&h.finalize()[..16])
}

/// Anonymous sealed box to a member's X25519 public key.
pub fn seal_to(recipient_dh_public: &[u8; 32], plaintext: &[u8]) -> Vec<u8> {
    let eph = StaticSecret::random_from_rng(OsRng);
    let eph_pub = XPublic::from(&eph);
    let shared = eph.diffie_hellman(&XPublic::from(*recipient_dh_public));
    let key = derive(shared.as_bytes(), b"orbit seal v1");
    let mut nonce = [0u8; 24];
    OsRng.fill_bytes(&mut nonce);
    let ct = XChaCha20Poly1305::new((&key).into())
        .encrypt(XNonce::from_slice(&nonce), Payload { msg: plaintext, aad: eph_pub.as_bytes() })
        .expect("encryption cannot fail");
    let mut out = Vec::with_capacity(56 + ct.len());
    out.extend_from_slice(eph_pub.as_bytes());
    out.extend_from_slice(&nonce);
    out.extend_from_slice(&ct);
    out
}

#[derive(Clone, Serialize, Deserialize, Zeroize, ZeroizeOnDrop)]
pub struct CircleKey {
    pub epoch: u32,
    key: [u8; 32],
}

impl CircleKey {
    pub fn generate(epoch: u32) -> Self {
        let mut key = [0u8; 32];
        OsRng.fill_bytes(&mut key);
        Self { epoch, key }
    }

    pub fn from_parts(epoch: u32, key: &[u8]) -> Result<Self, OrbitError> {
        let key: [u8; 32] = key.try_into().map_err(|_| OrbitError::Invalid("circle key must be 32 bytes".into()))?;
        Ok(Self { epoch, key })
    }

    pub fn key_bytes(&self) -> Vec<u8> {
        self.key.to_vec()
    }

    /// Opaque, unlinkable mailbox id for this circle+epoch on the relay.
    pub fn mailbox_id(&self) -> String {
        let k = derive(&self.key, b"orbit mailbox v1");
        hex(&Sha256::digest(k)[..16])
    }

    pub fn encrypt(&self, sender: &Identity, body: &[u8]) -> Vec<u8> {
        let signed = SignedBody { sender: sender.signing().verifying_key().to_bytes(), sig: sender.sign(body).to_vec(), body: body.to_vec() };
        let mut pt = postcard::to_allocvec(&signed).expect("serialize");
        pad(&mut pt);
        let mut nonce = [0u8; 24];
        OsRng.fill_bytes(&mut nonce);
        let header = self.header();
        let ct = self
            .aead()
            .encrypt(XNonce::from_slice(&nonce), Payload { msg: &pt, aad: &header })
            .expect("encryption cannot fail");
        let mut out = Vec::with_capacity(header.len() + 24 + ct.len());
        out.extend_from_slice(&header);
        out.extend_from_slice(&nonce);
        out.extend_from_slice(&ct);
        out
    }

    /// Returns (sender public id, body) after checking the signature.
    pub fn decrypt(&self, wire: &[u8]) -> Result<(String, Vec<u8>), OrbitError> {
        let header = self.header();
        if wire.len() < header.len() + 24 || wire[..header.len()] != header {
            return Err(OrbitError::Crypto("wrong version or epoch".into()));
        }
        let nonce = XNonce::from_slice(&wire[header.len()..header.len() + 24]);
        let pt = self
            .aead()
            .decrypt(nonce, Payload { msg: &wire[header.len() + 24..], aad: &header })
            .map_err(|_| OrbitError::Crypto("authentication failed".into()))?;
        let pt = unpad(&pt)?;
        let signed: SignedBody = postcard::from_bytes(pt).map_err(|e| OrbitError::Crypto(e.to_string()))?;
        let vk = VerifyingKey::from_bytes(&signed.sender).map_err(|_| OrbitError::Crypto("bad sender key".into()))?;
        let sig = Signature::from_slice(&signed.sig).map_err(|_| OrbitError::Crypto("bad signature".into()))?;
        vk.verify(&signed.body, &sig).map_err(|_| OrbitError::Crypto("signature mismatch".into()))?;
        Ok((hex(&signed.sender), signed.body))
    }

    fn header(&self) -> [u8; 5] {
        let e = self.epoch.to_be_bytes();
        [WIRE_VERSION, e[0], e[1], e[2], e[3]]
    }

    fn aead(&self) -> XChaCha20Poly1305 {
        let k = derive(&self.key, b"orbit enc v1");
        XChaCha20Poly1305::new((&k).into())
    }
}

#[derive(Serialize, Deserialize)]
struct SignedBody {
    sender: [u8; 32],
    sig: Vec<u8>,
    body: Vec<u8>,
}

fn derive(ikm: &[u8], info: &[u8]) -> [u8; 32] {
    let mut out = [0u8; 32];
    Hkdf::<Sha256>::new(None, ikm).expand(info, &mut out).expect("32 bytes is a valid length");
    out
}

/// 4-byte length prefix, then zero padding to the next bucket.
fn pad(buf: &mut Vec<u8>) {
    let len = buf.len() as u32;
    let mut framed = len.to_be_bytes().to_vec();
    framed.append(buf);
    let target = PAD_BUCKETS.iter().copied().find(|b| *b >= framed.len()).unwrap_or(framed.len().next_multiple_of(16384));
    framed.resize(target, 0);
    *buf = framed;
}

fn unpad(buf: &[u8]) -> Result<&[u8], OrbitError> {
    if buf.len() < 4 {
        return Err(OrbitError::Crypto("short plaintext".into()));
    }
    let len = u32::from_be_bytes(buf[..4].try_into().unwrap()) as usize;
    buf.get(4..4 + len).ok_or_else(|| OrbitError::Crypto("bad padding".into()))
}

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_and_tamper() {
        let alice = Identity::generate();
        let key = CircleKey::generate(0);
        let wire = key.encrypt(&alice, b"hello");
        assert_eq!(wire.len(), 5 + 24 + 256 + 16); // header+nonce+padded+tag
        let (who, body) = key.decrypt(&wire).unwrap();
        assert_eq!(who, alice.public_id());
        assert_eq!(body, b"hello");

        let mut bad = wire.clone();
        let n = bad.len();
        bad[n - 1] ^= 1;
        assert!(key.decrypt(&bad).is_err());
        assert!(CircleKey::generate(0).decrypt(&wire).is_err());
    }

    #[test]
    fn sealed_box() {
        let bob = Identity::generate();
        let sealed = seal_to(&bob.dh_public(), b"new key");
        assert_eq!(bob.open_sealed(&sealed).unwrap(), b"new key");
        assert!(Identity::generate().open_sealed(&sealed).is_err());
    }

    #[test]
    fn padding_hides_size() {
        let a = Identity::generate();
        let k = CircleKey::generate(1);
        assert_eq!(k.encrypt(&a, b"x").len(), k.encrypt(&a, &[7u8; 100]).len());
    }
}
