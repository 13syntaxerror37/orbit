"""Orbit's changes to CoMaps for iOS: every download through Orbit's Tor proxy.

1. Map files download with the ordinary HTTP downloader instead of iOS
   background sessions (those run outside the app, where the app's local
   proxy can't be reached).
2. The one URL session CoMaps uses goes through the HTTP CONNECT proxy on
   127.0.0.1 whose port Orbit stores in NSUserDefaults "OrbitMapProxyPort".
"""
import re, sys
src = sys.argv[1]

p = f"{src}/libs/storage/CMakeLists.txt"
s = open(p).read()
s = s.replace("""if (PLATFORM_IPHONE)
  append(SRC
    background_downloading/downloader_adapter_ios.h""", """if (FALSE)  # Orbit: no background sessions
  append(SRC
    background_downloading/downloader_adapter_ios.h""")
assert "if (FALSE)  # Orbit" in s
open(p, "w").write(s)

# The iOS source list names a file that no longer exists, and leaves out the
# URL session manager that http_client_apple.mm uses (the Xcode app adds it).
p = f"{src}/libs/platform/CMakeLists.txt"
s = open(p).read()
assert "    http_user_agent_ios.mm\n" in s
s = s.replace("    http_user_agent_ios.mm\n", "    http_session_manager.mm\n", 1)
# ed25519_apple.mm needs the app's Swift code; use the portable one (as Android does).
assert "    crypto/ed25519_apple.mm\n" in s
s = s.replace("    crypto/ed25519_apple.mm\n", "    crypto/ed25519_monocypher.cpp\n", 1)
old = "if (NOT PLATFORM_IPHONE)\n  target_link_libraries(${PROJECT_NAME} PUBLIC monocypher)"
assert old in s
s = s.replace(old, "if (TRUE)\n  target_link_libraries(${PROJECT_NAME} PUBLIC monocypher)")
open(p, "w").write(s)

p = f"{src}/libs/platform/http_session_manager.mm"
s = open(p).read()
old = "_session = [NSURLSession sessionWithConfiguration:[NSURLSessionConfiguration ephemeralSessionConfiguration]"
assert old in s
s = s.replace(old, "_session = [NSURLSession sessionWithConfiguration:OrbitProxiedConfiguration()")
s = s.replace("@implementation HttpSessionManager", """#import <Network/Network.h>

// Orbit: all of CoMaps' HTTP(S) goes through Orbit's local Tor proxy (HTTP
// CONNECT on 127.0.0.1). Port 1 (nothing listens) when Orbit has none, so
// requests fail rather than go out directly.
static NSURLSessionConfiguration * OrbitProxiedConfiguration()
{
  NSURLSessionConfiguration * c = [NSURLSessionConfiguration ephemeralSessionConfiguration];
  NSInteger port = [NSUserDefaults.standardUserDefaults integerForKey:@"OrbitMapProxyPort"];
  if (port <= 0)
    port = 1;
  nw_endpoint_t ep = nw_endpoint_create_host("127.0.0.1", [NSString stringWithFormat:@"%ld", (long)port].UTF8String);
  nw_proxy_config_t proxy = nw_proxy_config_create_http_connect(ep, nil);
  // proxyConfigurations (iOS 17) set by name: the CMake build doesn't see it in the headers.
  [c setValue:@[ proxy ] forKey:@"proxyConfigurations"];
  return c;
}

@implementation HttpSessionManager""", 1)
open(p, "w").write(s)
# No link-time optimisation: with it the static libraries hold LLVM bitcode,
# which libtool and xcodebuild -create-xcframework can't package.
p = f"{src}/CMakeLists.txt"
s = open(p).read()
assert "set (CMAKE_INTERPROCEDURAL_OPTIMIZATION True)" in s
s = s.replace("set (CMAKE_INTERPROCEDURAL_OPTIMIZATION True)", "set (CMAKE_INTERPROCEDURAL_OPTIMIZATION False)")
open(p, "w").write(s)

# Map styles: Orbit ships the standard (light/dark) style that Android uses,
# not the iPhone app's per-transport "walking" styles.
p = f"{src}/libs/indexer/map_style.cpp"
s = open(p).read()
assert s.count("#ifdef OMIM_OS_ANDROID") == 1 and s.count("#ifndef OMIM_OS_ANDROID") == 1
s = s.replace("#ifdef OMIM_OS_ANDROID", "#if 1  // Orbit: standard styles everywhere")
s = s.replace("#ifndef OMIM_OS_ANDROID", "#if 0  // Orbit: standard styles everywhere")
open(p, "w").write(s)

print("patched for iOS")
