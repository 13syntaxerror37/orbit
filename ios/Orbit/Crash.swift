import AudioToolbox
import CoreLocation
import CoreMotion
import SwiftUI
import UIKit
import UserNotifications

/// Crash detection on this phone. The accelerometer only runs while the Rust
/// core says the phone recently moved at driving speed (iOS keeps Orbit
/// running then because it is receiving location updates).
@MainActor
final class CrashSensor {
    private let motion = CMMotionManager()
    private let queue = OperationQueue()
    private var buffer: [AccelSample] = []
    private var ticker: Timer?
    private var alarm: Timer?
    private weak var model: AppModel?

    init(model: AppModel) {
        self.model = model
        queue.maxConcurrentOperationCount = 1
        motion.accelerometerUpdateInterval = 1.0 / 100.0 // a crash pulse is ~100 ms
    }

    /// Call after every location fix and when the app becomes active.
    func refresh() {
        guard let model else { return }
        let wanted = model.client.crashSensingWanted(nowMs: AppModel.nowMs())
        model.crashIncident = model.client.crashIncident()
        setSensing(wanted)
        if (wanted || model.crashIncident != nil) && ticker == nil { startTicker() }
        if let i = model.crashIncident, !i.escalated { startAlarm() }
    }

    private func setSensing(_ on: Bool) {
        guard motion.isAccelerometerAvailable, on != motion.isAccelerometerActive else { return }
        if on {
            let client = model!.client
            // Uptime -> wall clock offset for sample timestamps.
            let offset = Date().timeIntervalSince1970 - ProcessInfo.processInfo.systemUptime
            motion.startAccelerometerUpdates(to: queue) { [weak self] data, _ in
                guard let a = data?.acceleration, let d = data else { return }
                let g = Float((a.x * a.x + a.y * a.y + a.z * a.z).squareRoot())
                let t = UInt64((d.timestamp + offset) * 1000)
                Task { @MainActor in
                    guard let self else { return }
                    self.buffer.append(AccelSample(tMs: t, g: g))
                    if self.buffer.count >= 50 {
                        let batch = self.buffer; self.buffer.removeAll()
                        Task.detached {
                            let tick = (try? client.onAcceleration(samples: batch, nowMs: AppModel.nowMs())) ?? .idle
                            await self.handle(tick)
                        }
                    }
                }
            }
        } else {
            motion.stopAccelerometerUpdates()
            buffer.removeAll()
        }
    }

    private func startTicker() {
        ticker = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self, let model = self.model else { return }
                let client = model.client
                let tick = await Task.detached { (try? client.crashTick(nowMs: AppModel.nowMs())) ?? .idle }.value
                self.handle(tick)
                model.location.applyPolicy()
                model.crashIncident = client.crashIncident()
                let wanted = client.crashSensingWanted(nowMs: AppModel.nowMs())
                self.setSensing(wanted)
                if model.crashIncident == nil && !wanted { self.ticker?.invalidate(); self.ticker = nil }
            }
        }
    }

    func handle(_ tick: CrashTick) {
        guard let model else { return }
        switch tick {
        case let .detected(i):
            model.crashIncident = i
            startAlarm()
            notifySelf(title: i.test ? "Test: are you OK?" : "Possible crash detected. Are you OK?",
                        body: "Your circle has been told. If you don't answer, Orbit asks them for help in 60 seconds.")
            if ticker == nil { startTicker() }
            Task.detached { await model.sync() }
        case let .escalated(i):
            model.crashIncident = i
            stopAlarm()
            let number = Emergency.number()
            notifySelf(title: i.test ? "Test: your circle was asked to help" : "Your circle was asked to help",
                        body: i.test ? "In a real crash Orbit would now offer to call \(number)." : "Open Orbit to call \(number), or tap I'm OK if you're fine.")
            // iOS always asks before placing a call; this shows that prompt if Orbit is open.
            if !i.test && UIApplication.shared.applicationState == .active { Emergency.call(number) }
            Task.detached { await model.sync() }
        case .idle: break
        }
    }

    func startTest() {
        guard let model else { return }
        let c = model.client
        Task.detached { let t = (try? c.startTestCrash(nowMs: AppModel.nowMs())) ?? .idle; await self.handle(t) }
    }

    func imOk() {
        guard let model else { return }
        let c = model.client
        stopAlarm()
        model.crashIncident = nil
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ["crash-self"])
        Task.detached { try? c.crashImOk(); await model.sync() }
    }

    func needHelp() {
        guard let model else { return }
        let c = model.client
        Task.detached { let t = (try? c.crashNeedHelp()) ?? .idle; await self.handle(t) }
    }

    private func startAlarm() {
        guard alarm == nil else { return }
        alarm = Timer.scheduledTimer(withTimeInterval: 1.2, repeats: true) { _ in
            AudioServicesPlayAlertSound(SystemSoundID(1005))
            AudioServicesPlaySystemSound(kSystemSoundID_Vibrate)
        }
    }

    private func stopAlarm() { alarm?.invalidate(); alarm = nil }

    private func notifySelf(title: String, body: String) {
        let content = UNMutableNotificationContent()
        content.title = title; content.body = body
        content.sound = .defaultCritical
        content.interruptionLevel = .timeSensitive
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "crash-self", content: content, trigger: nil))
    }
}

enum Emergency {
    static func number() -> String {
        emergencyNumber(countryIso: Locale.current.region?.identifier ?? "")
    }

    /// Simulator and automated test runs never open the phone or Messages.
    /// (On a real phone iOS always shows its own "Call?" confirmation, and the
    /// text opens Messages pre-filled: a person has to press Call or Send.)
    static var blocked: Bool {
        #if targetEnvironment(simulator)
        return true
        #else
        return ProcessInfo.processInfo.arguments.contains { $0.hasPrefix("-ci") }
        #endif
    }

    static func call(_ number: String) {
        if blocked { print("Orbit test mode: blocked call to \(number)"); return }
        let digits = number.filter { $0.isNumber || $0 == "+" }
        if let url = URL(string: "tel://\(digits)") { UIApplication.shared.open(url) }
    }

    static func text(_ number: String, body: String) {
        if blocked { print("Orbit test mode: blocked text to \(number)"); return }
        let digits = number.filter { $0.isNumber || $0 == "+" }
        var c = URLComponents(); c.scheme = "sms"; c.path = digits
        c.queryItems = [URLQueryItem(name: "body", value: body)]
        // Messages wants "sms:NUMBER&body=..." on iOS.
        if let s = c.url?.absoluteString.replacingOccurrences(of: "?body=", with: "&body="), let url = URL(string: s) {
            UIApplication.shared.open(url)
        }
    }

    /// Street address: through the relay over Tor first; if that fails, Apple's
    /// geocoder as an emergency fallback, only when someone taps for help.
    static func address(client: OrbitClient, lat: Double, lon: Double) async -> String? {
        // The Tor lookup is a blocking call; give it 12 s, then move on.
        let viaTor: String? = await withCheckedContinuation { cont in
            let once = Once()
            DispatchQueue.global().async { let r = try? client.reverseGeocode(lat: lat, lon: lon); once.run { cont.resume(returning: r) } }
            DispatchQueue.global().asyncAfter(deadline: .now() + 12) { once.run { cont.resume(returning: nil) } }
        }
        if let viaTor { return viaTor }
        let marks = try? await CLGeocoder().reverseGeocodeLocation(CLLocation(latitude: lat, longitude: lon))
        guard let p = marks?.first else { return nil }
        return [p.subThoroughfare.map { "\($0) \(p.thoroughfare ?? "")" } ?? p.thoroughfare, p.locality, p.administrativeArea, p.postalCode]
            .compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ")
    }

    static func message(client: OrbitClient, circleId: String, member: Member) async -> (String, String?) {
        var addr: String?
        if let f = member.lastFix { addr = await address(client: client, lat: f.lat, lon: f.lon) }
        let text = (try? client.emergencyMessage(circleId: circleId, memberId: member.id, nowMs: AppModel.nowMs(), address: addr)) ?? ""
        return (text, addr)
    }
}

/// Runs its block at most once, from any thread.
final class Once: @unchecked Sendable {
    private let lock = NSLock()
    private var done = false
    func run(_ f: () -> Void) {
        lock.lock(); defer { lock.unlock() }
        if !done { done = true; f() }
    }
}

func mmss(_ ms: Int64) -> String {
    let s = max(0, ms / 1000)
    return String(format: "%02d:%02d", s / 60, s % 60)
}

/// Full-screen "Are you OK?" on this phone after a detected crash.
struct CrashOverlay: View {
    @EnvironmentObject var model: AppModel
    let incident: CrashIncident
    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { ctx in
            let left = Int64(incident.respondByMs) - Int64(ctx.date.timeIntervalSince1970 * 1000)
            let total = max(Int64(incident.respondByMs) - Int64(incident.detectedMs), 1)
            let number = Emergency.number()
            let tint = incident.escalated ? OrbitStyle.sos : OrbitStyle.amber
            ScrollView {
                VStack(spacing: 0) {
                    // Icon tile: 62 square, radius 19, amber at 18 % (mockup 04).
                    Image(systemName: "car.fill").font(.system(size: 26, weight: .semibold)).foregroundStyle(tint)
                        .frame(width: 62, height: 62).background(RoundedRectangle(cornerRadius: 19).fill(tint.opacity(0.18)))
                    if incident.test {
                        Text("TEST").font(.system(size: 12, weight: .bold)).tracking(3).foregroundStyle(tint)
                            .padding(.horizontal, 10).padding(.vertical, 4).background(Capsule().fill(tint.opacity(0.14))).padding(.top, 12)
                    }
                    if !incident.escalated {
                        Text("Are you OK?").font(.orbitScreenTitle).tracking(-0.78).foregroundStyle(OrbitStyle.ink).padding(.top, 18)
                        Text("It looks like you were in a car crash. Your circle has been told.")
                            .font(.orbitBody).foregroundStyle(OrbitStyle.ink2).multilineTextAlignment(.center).padding(.top, 8)
                        // Countdown ring: 110, 6 pt stroke, line-2 track, amber progress with round caps.
                        ZStack {
                            Circle().stroke(OrbitStyle.line2, lineWidth: 6)
                            Circle().trim(from: 0, to: CGFloat(max(left, 0)) / CGFloat(total))
                                .stroke(OrbitStyle.amber, style: StrokeStyle(lineWidth: 6, lineCap: .round))
                                .rotationEffect(.degrees(-90))
                            Text(mmss(left)).font(.orbitStatus).foregroundStyle(OrbitStyle.ink)
                        }
                        .frame(width: 110, height: 110).padding(.top, 26)
                        Text(incident.test ? "If you don't answer, Orbit asks your circle for help (test only, nothing is dialled)."
                             : "If you don't answer, Orbit tells your circle you need help and offers to call \(number).")
                            .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3).multilineTextAlignment(.center).padding(.top, 22)
                        Button("I'm OK") { model.crash.imOk() }.buttonStyle(PillButtonStyle()).padding(.top, 26)
                        Button("I need help") { model.crash.needHelp() }.buttonStyle(DangerButtonStyle()).padding(.top, 10)
                    } else {
                        Text("Your circle was asked to help").font(.orbitScreenTitle).tracking(-0.78).foregroundStyle(OrbitStyle.ink)
                            .multilineTextAlignment(.center).padding(.top, 18)
                        Text("They can see your live location, how long you've been unresponsive, and can call you or emergency services.")
                            .font(.orbitBody).foregroundStyle(OrbitStyle.ink2).multilineTextAlignment(.center).padding(.top, 8)
                        if !incident.test {
                            Button { Emergency.call(number) } label: { Label("Call \(number)", systemImage: "phone.fill") }
                                .buttonStyle(PillButtonStyle(color: OrbitStyle.sos)).padding(.top, 32)
                        }
                        Button("I'm OK now") { model.crash.imOk() }.buttonStyle(SecondaryButtonStyle()).padding(.top, incident.test ? 32 : 10)
                    }
                }
                .padding(.horizontal, 31).padding(.top, 72).padding(.bottom, 24)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(OrbitStyle.screen.ignoresSafeArea())
        }
    }
}

/// Red panel on a friend's card during a crash alert.
struct CrashPanel: View {
    @EnvironmentObject var model: AppModel
    let member: Member
    let circle: CircleSummary
    @State private var helpMode: String?

    var body: some View {
        if let k = member.crash {
            TimelineView(.periodic(from: .now, by: 1)) { ctx in
                let now = Int64(ctx.date.timeIntervalSince1970 * 1000)
                if !(k.phase == .okay && now - Int64(k.sinceMs) > 30 * 60_000) {
                    panel(k, now: now)
                }
            }
            .sheet(item: Binding(get: { helpMode.map { HelpMode(id: $0) } }, set: { helpMode = $0?.id })) { m in
                EmergencyHelpSheet(member: member, circle: circle, mode: m.id).presentationDetents([.medium, .large])
            }
        }
    }

    private struct HelpMode: Identifiable { let id: String }

    @ViewBuilder private func panel(_ k: MemberCrash, now: Int64) -> some View {
        let ok = k.phase == .okay
        let first = member.displayName.split(separator: " ").first.map(String.init) ?? member.displayName
        let number = Emergency.number()
        VStack(alignment: .leading, spacing: 8) {
            Text((k.phase == .checking ? "Possible car crash" : k.phase == .needsHelp ? "Not responding after a possible crash" : "Said they're OK after a crash alert") + (k.test ? " (test)" : ""))
                .fontWeight(.bold).foregroundStyle(ok ? .green : OrbitStyle.sos)
            if !ok {
                Text("Unresponsive for \(mmss(now - Int64(k.detectedMs)))").font(.orbitStatus).foregroundStyle(OrbitStyle.sos)
                if let phone = member.phone {
                    HStack {
                        HelpButton(title: "Call \(first)", icon: "phone.fill") { Emergency.call(phone) }
                        HelpButton(title: "Text \(first)", icon: "message.fill") {
                            Emergency.text(phone, body: "Are you OK? Orbit says you may have been in a car crash. Reply or call me.")
                        }
                    }
                }
                HStack {
                    HelpButton(title: "Call \(number)", icon: "phone.fill", strong: true) { helpMode = "call" }
                    HelpButton(title: "Text \(number)", icon: "message.fill", strong: true) { helpMode = "text" }
                }
                if member.phone == nil {
                    Text("\(first) hasn't shared a phone number in Orbit.").font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        .padding(12).frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 18).fill((ok ? Color.green : OrbitStyle.sos).opacity(0.12)))
    }
}

struct HelpButton: View {
    let title: String
    let icon: String
    var strong = false
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Label(title, systemImage: icon).font(.subheadline.weight(.semibold)).lineLimit(1)
                .frame(maxWidth: .infinity, minHeight: 44)
                .background(Capsule().fill(strong ? OrbitStyle.sos : OrbitStyle.screen))
                .foregroundStyle(strong ? Color.white : OrbitStyle.ink)
        }
        .buttonStyle(.plain)
    }
}

/// Calling or texting emergency services for a friend, with their location
/// ready: copied to the clipboard, shown large to read out, or filled into a text.
struct EmergencyHelpSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let member: Member
    let circle: CircleSummary
    let mode: String
    @State private var message: String?
    @State private var address: String?

    var body: some View {
        let number = Emergency.number()
        VStack(alignment: .leading, spacing: 12) {
            Text(mode == "call" ? "Calling \(number) for \(member.displayName)" : "Texting \(number) for \(member.displayName)").font(.title2.bold())
            if message == nil {
                HStack { ProgressView(); Text("Getting their street address…") }
            } else if mode == "call" {
                Text("Tell the dispatcher:").fontWeight(.semibold)
                if let address { Text(address).font(.title2.bold()) }
                if let f = member.lastFix { Text(String(format: "GPS: %.5f, %.5f", f.lat, f.lon)).font(.title3) }
                Text("Possible car crash. \(member.displayName) hasn't responded.")
                Text("The full message with a map link is copied. Paste it into a text if they ask.").font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
                Button { Emergency.call(number) } label: { Label("Call \(number) now", systemImage: "phone.fill") }
                    .buttonStyle(PillButtonStyle(color: OrbitStyle.sos))
            }
            if member.lastFix == nil { Text("Orbit doesn't have their location yet.").foregroundStyle(OrbitStyle.sos) }
            Spacer()
        }
        .padding(24)
        .task {
            let (text, addr) = await Emergency.message(client: model.client, circleId: circle.id, member: member)
            message = text; address = addr
            UIPasteboard.general.string = text
            if mode == "text" { Emergency.text(number, body: text); dismiss() }
        }
    }
}

/// Safety settings: crash detection, shared phone number, test alert.
struct SafetySheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var enabled = true
    @State private var phone = ""
    @State private var error: String?
    @State private var relay = AppModel.relay
    @State private var relaySaved = false
    @AppStorage("appearance") private var appearance = "system"

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                SheetTitle(title: "Safety")
                Text("Appearance").font(.orbitRowTitle).foregroundStyle(OrbitStyle.ink)
                Segmented(options: [("system", "System"), ("light", "Light"), ("dark", "Dark")], selection: $appearance)
                Hairline()
                Toggle(isOn: Binding(get: { enabled }, set: { v in enabled = v; let c = model.client; Task.detached { try? c.setCrashDetection(enabled: v) } })) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Crash detection").font(.orbitRowTitle).foregroundStyle(OrbitStyle.ink)
                        Text("While you're in a moving car, Orbit watches for a crash. If it detects one it alarms and asks if you're OK, and tells your circles with your location, even if sharing is paused. With no answer in 60 seconds it asks them to help and offers to call emergency services.")
                            .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
                    }
                }
                .tint(OrbitStyle.accent)
                Hairline()
                Text("Your phone number").font(.orbitRowTitle).foregroundStyle(OrbitStyle.ink)
                Text("Shared end-to-end encrypted with your circles so they can call or text you after a crash alert.").font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
                TextField("Phone number", text: $phone).textFieldStyle(RoundedFieldStyle()).keyboardType(.phonePad)
                if let error { Text(error).font(.footnote).foregroundStyle(OrbitStyle.sos) }
                Button("Save phone number") {
                    let p = phone, c = model.client
                    Task.detached {
                        do { try c.setMyPhone(phone: p.isEmpty ? nil : p); await model.sync() }
                        catch { await MainActor.run { self.error = "That doesn't look like a phone number" } }
                    }
                }.buttonStyle(PillButtonStyle())
                Hairline()
                Text("Try it").font(.orbitRowTitle).foregroundStyle(OrbitStyle.ink)
                Text("Runs the real alert. Your circles see it marked as a test, and nothing is dialled.").font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
                Button("Test crash alert") { model.crash.startTest(); dismiss() }.buttonStyle(SecondaryButtonStyle())
                Hairline()
                Text("Relay server").font(.orbitRowTitle).foregroundStyle(OrbitStyle.ink)
                Text("The .onion address of your relay. Everyone in a circle must use the same one.").font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
                TextField("Relay address", text: $relay).textFieldStyle(RoundedFieldStyle())
                    .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
                let clean = normalizeRelayAddress(input: relay)
                Button("Use this relay") {
                    if let clean { UserDefaults.standard.set(clean, forKey: "relay"); relaySaved = true }
                }.buttonStyle(SecondaryButtonStyle()).disabled(clean == nil || clean == AppModel.relay)
                if AppModel.relay.hasSuffix(".onion"), let link = relayLink(relay: AppModel.relay), let url = URL(string: link) {
                    ShareLink(item: url, message: Text("Join me on Orbit. Tap to set it up (you'll only need to enter your name):")) {
                        Text("Share setup link").font(.orbitButton).foregroundStyle(OrbitStyle.accentInk).frame(maxWidth: .infinity, minHeight: 44)
                    }
                }
                if relaySaved {
                    Text("Saved. Close Orbit from the app switcher and open it again to connect to the new relay.")
                        .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
                }
            }
            .padding(.horizontal, 19).padding(.top, 24).padding(.bottom, 27)
        }
        .onAppear { enabled = model.client.crashDetectionEnabled(); phone = model.client.myPhone() ?? "" }
    }
}
