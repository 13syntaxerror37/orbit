// Orbit's iOS bridge to the CoMaps map engine (offline OpenStreetMap maps).
// Plain Objective-C, so Swift can use it. Implemented in OrbitMapKit.mm.
#import <UIKit/UIKit.h>

NS_ASSUME_NONNULL_BEGIN

typedef NS_ENUM(NSInteger, OMKRegionStatus) {
  OMKRegionStatusNotDownloaded = 0,
  OMKRegionStatusDownloading = 1,
  OMKRegionStatusFailed = 2,
  OMKRegionStatusOnDisk = 3,
};

/// A region map (a country or part of one).
@interface OMKRegion : NSObject
@property(nonatomic, readonly) NSString * regionId;
@property(nonatomic, readonly) NSString * name;
@property(nonatomic, readonly) int64_t bytes;
@property(nonatomic, readonly) int64_t downloaded;
@property(nonatomic, readonly) OMKRegionStatus status;
@end

@interface OMKEngine : NSObject
/// Starts the engine once. `resources`: folder with the engine's data files
/// (fonts, styles, symbols, classificator...). `storage`: writable folder for
/// map files and settings. `proxyPort`: local HTTPS proxy (Orbit's Tor
/// client); every download goes through it, and with port 0 nothing is downloaded.
+ (BOOL)startWithResources:(NSString *)resources storage:(NSString *)storage proxyPort:(int)proxyPort;
+ (BOOL)isStarted;
+ (void)setDark:(BOOL)dark;

/// Bytes of the world overview map still to download: 0 = on the phone, < 0 = disk error.
+ (int64_t)worldBytesToDownload;
+ (void)downloadWorldWithProgress:(void (^)(int64_t done, int64_t total))progress
                             done:(void (^)(BOOL ok))done;

/// Called on the main thread with the region under the middle of the map when
/// it isn't on the phone (nil otherwise), and again as it downloads.
+ (void)setRegionHandler:(nullable void (^)(OMKRegion * _Nullable region))handler;
+ (void)downloadRegion:(NSString *)regionId;
+ (void)cancelRegion:(NSString *)regionId;
+ (void)retryRegion:(NSString *)regionId;
+ (NSArray<OMKRegion *> *)downloadedRegions;
+ (void)deleteRegion:(NSString *)regionId;
@end

/// The map. One at a time.
@interface OMKMapView : UIView
/// Called on the main thread whenever the drawn map moves (each animation frame).
@property(nonatomic, copy, nullable) void (^onViewportChanged)(void);
/// Called once the map has drawn for the first time.
@property(nonatomic, copy, nullable) void (^onReady)(void);
/// View coordinates (points) of a place.
- (CGPoint)pointForLatitude:(double)lat longitude:(double)lon;
/// Points per metre at a latitude, for drawing circles of a given radius.
- (CGFloat)pointsPerMeterAtLatitude:(double)lat;
- (void)setCenterLatitude:(double)lat longitude:(double)lon zoom:(int)zoom animated:(BOOL)animated;
- (void)showNorth:(double)north south:(double)south east:(double)east west:(double)west
          maxZoom:(int)maxZoom animated:(BOOL)animated;
- (int)zoom;
/// Keeps the scale bar, © OpenStreetMap and the compass clear of the app's bars (points).
- (void)setTopInset:(CGFloat)top bottomInset:(CGFloat)bottom;
@end

NS_ASSUME_NONNULL_END
