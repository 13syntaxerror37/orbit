// Orbit's iOS bridge to the CoMaps engine. Modelled on CoMaps' own iOS app
// (EAGLView.mm, MapViewController.mm, MWMMapWidgets.mm) and on the Android
// SDK's DownloadResourcesLegacyActivity.cpp, trimmed to what Orbit needs.
#import "OrbitMapKit.h"
#import "MetalContextFactory.h"

#import <MetalKit/MetalKit.h>

#include "map/framework.hpp"

#include "drape_frontend/gui/skin.hpp"
#include "drape_frontend/user_event_stream.hpp"
#include "drape_frontend/visual_params.hpp"
#include "drape/visual_scale.hpp"

#include "storage/downloader.hpp"
#include "storage/storage.hpp"
#include "storage/storage_defines.hpp"

#include "platform/downloader_defines.hpp"
#include "platform/http_request.hpp"
#include "platform/platform.hpp"

#include "geometry/mercator.hpp"

#include "editor/osm_editor.hpp"
#include "indexer/classificator_loader.hpp"
#include "indexer/map_style.hpp"
#include "indexer/map_style_reader.hpp"
#include "platform/settings.hpp"
#include "map/gps_tracker.hpp"
#include "storage/country_info_getter.hpp"

#include "base/logging.hpp"

#include <atomic>
#include <cxxabi.h>
#include <dlfcn.h>
#include <functional>
#include <typeinfo>
#include <memory>
#include <vector>

namespace
{
Framework * g_framework = nullptr;
Framework & F() { return *g_framework; }

// World overview map download (as the Android SDK does it).
std::vector<platform::CountryFile> g_worldFiles;
int64_t g_worldTotal = 0;
int64_t g_worldDone = 0;
std::shared_ptr<downloader::HttpRequest> g_worldRequest;
std::unique_ptr<storage::MapFilesDownloader> g_worldDownloader;

// Region under the middle of the map.
storage::CountryId g_region;
void (^g_regionHandler)(OMKRegion *) = nil;
int g_storageSlot = -1;
}  // namespace

@interface OMKRegion ()
- (instancetype)initWithId:(storage::CountryId const &)rid;
@end

@implementation OMKRegion
- (instancetype)initWithId:(storage::CountryId const &)rid
{
  self = [super init];
  if (self)
  {
    auto const & s = F().GetStorage();
    storage::NodeAttrs a;
    s.GetNodeAttrs(rid, a);
    storage::NodeStatuses st;
    s.GetNodeStatuses(rid, st);
    _regionId = @(rid.c_str());
    _name = @(a.m_nodeLocalName.c_str());
    _bytes = static_cast<int64_t>(a.m_mwmSize);
    _downloaded = static_cast<int64_t>(a.m_downloadingProgress.m_bytesDownloaded);
    switch (st.m_status)
    {
    case storage::NodeStatus::Downloading:
    case storage::NodeStatus::Applying:
    case storage::NodeStatus::InQueue: _status = OMKRegionStatusDownloading; break;
    case storage::NodeStatus::Error: _status = OMKRegionStatusFailed; break;
    case storage::NodeStatus::OnDisk:
    case storage::NodeStatus::OnDiskOutOfDate: _status = OMKRegionStatusOnDisk; break;
    default: _status = OMKRegionStatusNotDownloaded; break;
    }
    if (a.m_downloadingProgress.m_bytesTotal > 0 && _status == OMKRegionStatusDownloading)
      _bytes = static_cast<int64_t>(a.m_downloadingProgress.m_bytesTotal);
  }
  return self;
}
@end

static void ReportRegion()
{
  if (!g_regionHandler)
    return;
  if (g_region.empty())
  {
    g_regionHandler(nil);
    return;
  }
  OMKRegion * r = [[OMKRegion alloc] initWithId:g_region];
  g_regionHandler(r.status == OMKRegionStatusOnDisk ? nil : r);
}

@implementation OMKEngine

// While the engine starts, log every C++ exception it throws (type and call
// stack): one thrown inside the Framework constructor ends the app without a
// message. Engine code linked into this library calls this __cxa_throw, which
// passes on to the system one.
static std::atomic<bool> g_logThrows{false};
extern "C" void __cxa_throw(void * obj, std::type_info * tinfo, void (*dest)(void *))
{
  using Real = void (*)(void *, std::type_info *, void (*)(void *));
  static Real real = reinterpret_cast<Real>(dlsym(RTLD_NEXT, "__cxa_throw"));
  if (g_logThrows.load())
  {
    int status = 0;
    char * name = abi::__cxa_demangle(tinfo->name(), nullptr, nullptr, &status);
    NSLog(@"OrbitMapKit: exception %s thrown at:\n%@", name ? name : tinfo->name(), NSThread.callStackSymbols);
    free(name);
  }
  real(obj, tinfo, dest);
  __builtin_unreachable();
}

// The engine's start-up steps one by one, each caught, so a missing file or
// setting is logged with its reason. (Inside the Framework constructor an
// exception ends the app without a message.)
static BOOL OrbitProbe()
{
  BOOL ok = YES;
  auto step = [&ok](char const * name, std::function<void()> const & fn) {
    try { fn(); }
    catch (std::exception const & e) { ok = NO; NSLog(@"OrbitMapKit: %s failed: %s", name, e.what()); }
    catch (...) { ok = NO; NSLog(@"OrbitMapKit: %s failed", name); }
  };
  step("classificator.txt", [] { GetPlatform().GetReader("classificator.txt"); });
  step("types.txt", [] { GetPlatform().GetReader("types.txt"); });
  step("drawing rules", [] { GetStyleReader().GetDrawingRulesReader(); });
  step("classificator", [] { classificator::Load(); });
  step("country info", [] { storage::CountryInfoReader::CreateCountryInfoGetter(GetPlatform()); });
  step("gps track", [] { GpsTracker::Instance(); });
  step("editor", [] { osm::Editor::Instance(); });
  NSLog(@"OrbitMapKit: start-up checks %s", ok ? "passed" : "failed");
  return ok;
}

+ (BOOL)startWithResources:(NSString *)resources storage:(NSString *)storage proxyPort:(int)proxyPort
{
  if (g_framework)
    return YES;
  // Read by the patched http_session_manager.mm: every request goes through this proxy.
  [NSUserDefaults.standardUserDefaults setInteger:(proxyPort > 0 ? proxyPort : 1) forKey:@"OrbitMapProxyPort"];
  [NSFileManager.defaultManager createDirectoryAtPath:storage withIntermediateDirectories:YES attributes:nil error:nil];
  Platform & pl = GetPlatform();
  pl.SetResourceDir(std::string(resources.UTF8String) + "/");
  pl.SetWritableDirForTests(std::string(storage.UTF8String) + "/");
  pl.SetSettingsDir(std::string(storage.UTF8String) + "/");
  // The iPhone build defaults to the "walking" style, whose files Orbit doesn't
  // ship; use the standard style (light/dark), as on Android.
  {
    std::string style;
    if (!settings::Get("MapStyleKeyV1", style) || MapStyleFromSettings(style) != MapStyleDefaultDark)
      settings::Set("MapStyleKeyV1", MapStyleToString(MapStyleDefaultLight));
    GetStyleReader().SetCurrentStyle(MapStyleDefaultLight);
  }
  if (!OrbitProbe())
    return NO;
  g_logThrows = true;
  g_framework = new Framework();
  g_logThrows = false;
  // Flat map only: no 3D buildings or tilted view (less GPU work; the overlay stays exact).
  F().Allow3dMode(false, false);
  F().Save3dMode(false, false);
  // Orbit shows no place cards.
  F().SetPlacePageListeners([] { F().DeactivateMapSelection(); }, [] {}, [] {}, [] {});
  return YES;
}

+ (BOOL)isStarted
{
  return g_framework != nullptr;
}

+ (void)setDark:(BOOL)dark
{
  if (!g_framework)
    return;
  auto const want = dark ? MapAppearance::Dark : MapAppearance::Light;
  if (F().CurrentMapAppearance() != want)
    F().SwitchToMapAppearance(want);
}

+ (int64_t)worldBytesToDownload
{
  g_worldFiles.clear();
  g_worldTotal = 0;
  g_worldDone = 0;
  auto const status = F().GetStorage().GetForceDownloadWorlds(g_worldFiles);
  if (status == storage::Storage::WorldStatus::ERROR_CREATE_FOLDER ||
      status == storage::Storage::WorldStatus::ERROR_MOVE_FILE)
    return -1;
  if (status == storage::Storage::WorldStatus::WAS_MOVED)
  {
    F().DeregisterAllMaps();
    F().RegisterAllMaps();
  }
  for (auto const & cf : g_worldFiles)
    g_worldTotal += cf.GetRemoteSize();
  return g_worldTotal;
}

+ (void)downloadWorldWithProgress:(void (^)(int64_t, int64_t))progress done:(void (^)(BOOL))done
{
  if (g_worldFiles.empty())
  {
    F().DeregisterAllMaps();
    F().RegisterAllMaps();
    done(YES);
    return;
  }
  if (!g_worldDownloader)
    g_worldDownloader = storage::GetDownloader();
  auto & storage = F().GetStorage();
  g_worldDownloader->SetDataVersion(storage.GetCurrentDataVersion());
  g_worldDownloader->EnsureMetaConfigReady([progress, done, &storage]()
  {
    auto const & cf = g_worldFiles.back();
    auto const fileName = cf.GetFileName(MapFileType::Map);
    g_worldRequest.reset(downloader::HttpRequest::GetFile(
        g_worldDownloader->MakeUrlListLegacy(fileName), storage.GetFilePath(cf.GetName(), MapFileType::Map),
        cf.GetRemoteSize(),
        [progress, done](downloader::HttpRequest const & req)
        {
          bool const ok = req.GetStatus() == downloader::DownloadStatus::Completed;
          dispatch_async(dispatch_get_main_queue(), ^{
            g_worldRequest.reset();
            if (!ok)
            {
              done(NO);
              return;
            }
            g_worldDone += g_worldFiles.back().GetRemoteSize();
            g_worldFiles.pop_back();
            [OMKEngine downloadWorldWithProgress:progress done:done];
          });
        },
        [progress](downloader::HttpRequest const & req)
        {
          int64_t const d = g_worldDone + req.GetProgress().m_bytesDownloaded;
          int64_t const t = g_worldTotal;
          dispatch_async(dispatch_get_main_queue(), ^{ progress(d, t); });
        },
        0, false));
  });
}

+ (void)setRegionHandler:(void (^)(OMKRegion *))handler
{
  g_regionHandler = [handler copy];
  if (!g_framework)
    return;
  if (!handler)
  {
    F().SetCurrentCountryChangedListener(nullptr);
    return;
  }
  F().SetCurrentCountryChangedListener([](storage::CountryId const & rid)
  {
    g_region = rid;
    ReportRegion();
  });
  if (g_storageSlot < 0)
  {
    g_storageSlot = F().GetStorage().Subscribe(
        [](storage::CountryId const & rid) { if (rid == g_region) ReportRegion(); },
        [](storage::CountryId const & rid, downloader::Progress const &) { if (rid == g_region) ReportRegion(); });
  }
  g_region = F().GetLastReportedCountry();
  ReportRegion();
}

+ (void)downloadRegion:(NSString *)regionId
{
  F().GetStorage().DownloadNode(regionId.UTF8String);
}

+ (void)cancelRegion:(NSString *)regionId
{
  F().GetStorage().CancelDownloadNode(regionId.UTF8String);
}

+ (void)retryRegion:(NSString *)regionId
{
  F().GetStorage().RetryDownloadNode(regionId.UTF8String);
}

+ (NSArray<OMKRegion *> *)downloadedRegions
{
  NSMutableArray * out = [NSMutableArray array];
  if (!g_framework)
    return out;
  auto const & s = F().GetStorage();
  // Walk the tree down to the downloaded leaves (a country's groups are "partly" downloaded).
  std::vector<storage::CountryId> todo{s.GetRootId()};
  while (!todo.empty())
  {
    auto const id = todo.back();
    todo.pop_back();
    storage::CountriesVec downloaded, available;
    s.GetChildrenInGroups(id, downloaded, available, true);
    for (auto const & c : downloaded)
    {
      if (s.IsLeaf(c))
        [out addObject:[[OMKRegion alloc] initWithId:c]];
      else
        todo.push_back(c);
    }
  }
  [out sortUsingComparator:^NSComparisonResult(OMKRegion * a, OMKRegion * b) { return [a.name compare:b.name]; }];
  return out;
}

+ (void)deleteRegion:(NSString *)regionId
{
  F().GetStorage().DeleteNode(regionId.UTF8String);
}

@end

// --------------------------------------------------------------------- map view

@implementation OMKMapView
{
  drape_ptr<dp::GraphicsContextFactory> m_factory;
  std::unique_ptr<gui::Skin> m_skin;
  CGRect m_lastFrame;
  BOOL m_engineCreated;
  CGFloat m_top;
  CGFloat m_bottom;
}

+ (Class)layerClass
{
  return [CAMetalLayer class];
}

- (instancetype)initWithFrame:(CGRect)frame
{
  self = [super initWithFrame:frame];
  if (self)
  {
    self.multipleTouchEnabled = YES;
    self.contentScaleFactor = UIScreen.mainScreen.nativeScale;
    CAMetalLayer * layer = (CAMetalLayer *)self.layer;
    layer.device = MTLCreateSystemDefaultDevice();
    layer.opaque = YES;
    m_lastFrame = CGRectZero;
  }
  return self;
}

- (CGSize)pixelSize
{
  return CGSizeMake(self.bounds.size.width * self.contentScaleFactor, self.bounds.size.height * self.contentScaleFactor);
}

- (void)createEngineIfNeeded
{
  if (m_engineCreated || !g_framework)
    return;
  CGSize const px = [self pixelSize];
  if (px.width < 1 || px.height < 1)
    return;
  m2::PointU const size(static_cast<uint32_t>(px.width), static_cast<uint32_t>(px.height));
  m_factory = make_unique_dp<MetalContextFactory>((CAMetalLayer *)self.layer, size);

  Framework::DrapeCreationParams p;
  p.m_apiVersion = dp::ApiVersion::Metal;
  p.m_surfaceWidth = size.x;
  p.m_surfaceHeight = size.y;
  p.m_visualScale = dp::VisualScale(163.0 * self.contentScaleFactor);
  m_skin = std::make_unique<gui::Skin>(gui::ResolveGuiSkinFile("default"), p.m_visualScale);
  m_skin->Resize(size.x, size.y);
  m_skin->ForEach([&p](gui::EWidget w, gui::Position const & pos) { p.m_widgetsInitInfo[w] = pos; });

  __weak OMKMapView * weakSelf = self;
  F().SetViewportListener([weakSelf](ScreenBase const &)
  {
    OMKMapView * s = weakSelf;
    if (s.onViewportChanged)
      s.onViewportChanged();
  });
  F().CreateDrapeEngine(make_ref(m_factory), std::move(p));
  m_engineCreated = YES;
  [self updateWidgets];
  dispatch_async(dispatch_get_main_queue(), ^{
    OMKMapView * s = weakSelf;
    if (s.onReady)
      s.onReady();
  });
}

- (void)layoutSubviews
{
  [super layoutSubviews];
  if (!m_engineCreated)
  {
    [self createEngineIfNeeded];
    m_lastFrame = self.frame;
    return;
  }
  if (!CGRectEqualToRect(m_lastFrame, self.frame))
  {
    m_lastFrame = self.frame;
    CGSize const px = [self pixelSize];
    F().OnSize(static_cast<int>(px.width), static_cast<int>(px.height));
    if (m_skin)
      m_skin->Resize(px.width, px.height);
    [self updateWidgets];
  }
}

- (void)didMoveToWindow
{
  [super didMoveToWindow];
  if (!g_framework || !m_engineCreated)
    return;
  // Stop drawing while the map isn't on screen (battery).
  if (self.window)
    F().SetRenderingEnabled(make_ref(m_factory));
  else
    F().SetRenderingDisabled(false);
}

- (void)dealloc
{
  if (g_framework && m_engineCreated)
  {
    F().SetViewportListener(nullptr);
    F().SetRenderingDisabled(true);
  }
}

- (void)setTopInset:(CGFloat)top bottomInset:(CGFloat)bottom
{
  m_top = top;
  m_bottom = bottom;
  [self updateWidgets];
}

- (void)updateWidgets
{
  if (!m_engineCreated)
    return;
  CGFloat const vs = F().GetVisualScale();
  CGFloat const h = self.bounds.size.height;
  CGFloat const w = self.bounds.size.width;
  gui::TWidgetsLayoutInfo layout;
  layout[gui::WIDGET_SCALE_FPS_LABEL] = m2::PointF(0, m_top * vs);
  layout[gui::WIDGET_COMPASS] = m2::PointF((w - 36) * vs, (m_top + 30) * vs);
  layout[gui::WIDGET_COPYRIGHT] = m2::PointF(12 * vs, (h - m_bottom - 24) * vs);
  layout[gui::WIDGET_RULER] = m2::PointF(12 * vs, (h - m_bottom - 24) * vs);
  F().SetWidgetLayout(std::move(layout));
}

// Projection: the 2D map is affine, so three points give the whole transform.
- (CGPoint)pointForLatitude:(double)lat longitude:(double)lon
{
  if (!m_engineCreated)
    return CGPointZero;
  m2::PointD const p = F().GtoP(mercator::FromLatLon(lat, lon));
  CGFloat const s = self.contentScaleFactor;
  return CGPointMake(p.x / s, p.y / s);
}

- (CGFloat)pointsPerMeterAtLatitude:(double)lat
{
  if (!m_engineCreated)
    return 0;
  m2::PointD const c = mercator::FromLatLon(lat, 0);
  double const unitsPerMetre = 1.0 / (111319.49 * cos(lat * M_PI / 180.0));
  m2::PointD const a = F().GtoP(c);
  m2::PointD const b = F().GtoP(c + m2::PointD(1, 0));
  double const pxPerUnit = a.Length(b);
  return pxPerUnit * unitsPerMetre / self.contentScaleFactor;
}

- (void)setCenterLatitude:(double)lat longitude:(double)lon zoom:(int)zoom animated:(BOOL)animated
{
  if (m_engineCreated)
    F().SetViewportCenter(mercator::FromLatLon(lat, lon), zoom, animated);
}

- (void)showNorth:(double)north south:(double)south east:(double)east west:(double)west
          maxZoom:(int)maxZoom animated:(BOOL)animated
{
  if (!m_engineCreated)
    return;
  m2::RectD r(mercator::FromLatLon(south, west), mercator::FromLatLon(north, east));
  F().ShowRect(r, maxZoom, animated, false);
}

- (int)zoom
{
  return m_engineCreated ? F().GetDrawScale() : 0;
}

// Touches: the same events CoMaps' MapViewController sends to the engine.
- (void)send:(df::TouchEvent::ETouchType)type touches:(NSSet *)touches event:(UIEvent *)event
{
  if (!m_engineCreated)
    return;
  NSArray * all = [[event allTouches] allObjects];
  if (all.count < 1)
    return;
  CGFloat const s = self.contentScaleFactor;
  df::TouchEvent e;
  e.SetTouchType(type);
  UITouch * t0 = all[0];
  df::Touch a;
  CGPoint const p0 = [t0 locationInView:self];
  a.m_location = m2::PointD(p0.x * s, p0.y * s);
  a.m_id = reinterpret_cast<int64_t>(t0);
  e.SetFirstTouch(a);
  if (all.count > 1)
  {
    UITouch * t1 = all[1];
    df::Touch b;
    CGPoint const p1 = [t1 locationInView:self];
    b.m_location = m2::PointD(p1.x * s, p1.y * s);
    b.m_id = reinterpret_cast<int64_t>(t1);
    e.SetSecondTouch(b);
  }
  NSArray * toggled = [touches allObjects];
  for (NSUInteger i = 0; i < MIN(toggled.count, (NSUInteger)2); ++i)
  {
    int64_t const tid = reinterpret_cast<int64_t>(toggled[i]);
    int8_t idx = df::TouchEvent::INVALID_MASKED_POINTER;
    if (e.GetFirstTouch().m_id == tid)
      idx = 0;
    else if (e.GetSecondTouch().m_id == tid)
      idx = 1;
    if (e.GetFirstMaskedPointer() == df::TouchEvent::INVALID_MASKED_POINTER)
      e.SetFirstMaskedPointer(idx);
    else
      e.SetSecondMaskedPointer(idx);
  }
  F().TouchEvent(e);
}

- (void)touchesBegan:(NSSet<UITouch *> *)touches withEvent:(UIEvent *)event
{
  [self send:df::TouchEvent::TOUCH_DOWN touches:touches event:event];
}

- (void)touchesMoved:(NSSet<UITouch *> *)touches withEvent:(UIEvent *)event
{
  [self send:df::TouchEvent::TOUCH_MOVE touches:nil event:event];
}

- (void)touchesEnded:(NSSet<UITouch *> *)touches withEvent:(UIEvent *)event
{
  [self send:df::TouchEvent::TOUCH_UP touches:touches event:event];
}

- (void)touchesCancelled:(NSSet<UITouch *> *)touches withEvent:(UIEvent *)event
{
  [self send:df::TouchEvent::TOUCH_CANCEL touches:touches event:event];
}

@end
