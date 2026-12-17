// Orbit's small addition to the CoMaps Android SDK: what the Orbit app needs
// to draw its own members, places and trips on top of the CoMaps map.
// Copied into android/sdk/src/main/cpp by comaps/build-sdk.sh.
#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "geometry/mercator.hpp"
#include "geometry/rect2d.hpp"

namespace
{
jobject g_viewportListener = nullptr;
}  // namespace

extern "C"
{
// static native void nativeSetViewportListener(@Nullable ViewportListener listener);
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_OrbitBridge_nativeSetViewportListener(JNIEnv * env, jclass,
                                                                                      jobject listener)
{
  if (g_viewportListener)
  {
    env->DeleteGlobalRef(g_viewportListener);
    g_viewportListener = nullptr;
  }
  if (!listener)
  {
    frm()->SetViewportListener(nullptr);
    return;
  }
  g_viewportListener = env->NewGlobalRef(listener);
  // Called on the UI thread whenever the drawn viewport moves (each frame of an animation).
  frm()->SetViewportListener([](ScreenBase const &)
  {
    if (!g_viewportListener)
      return;
    JNIEnv * env = jni::GetEnv();
    static jmethodID const m = jni::GetMethodID(env, g_viewportListener, "onViewportChanged", "()V");
    env->CallVoidMethod(g_viewportListener, m);
  });
}

// static native double[] nativeGetGtoP();
// Mercator -> screen pixel matrix: px = mx*a[0] + my*a[2] + a[4], py = mx*a[1] + my*a[3] + a[5].
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_OrbitBridge_nativeGetGtoP(JNIEnv * env, jclass)
{
  // The 2D projection is affine, so three points give the whole matrix.
  ::Framework * f = frm();
  m2::PointD const o = f->GtoP(m2::PointD(0, 0));
  m2::PointD const x = f->GtoP(m2::PointD(1, 0)) - o;
  m2::PointD const y = f->GtoP(m2::PointD(0, 1)) - o;
  jdouble v[6] = {x.x, x.y, y.x, y.y, o.x, o.y};
  jdoubleArray a = env->NewDoubleArray(6);
  env->SetDoubleArrayRegion(a, 0, 6, v);
  return a;
}

// static native void nativeShowRect(double north, double south, double east, double west, int maxZoom, boolean animate);
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_OrbitBridge_nativeShowRect(JNIEnv *, jclass, jdouble north,
                                                                           jdouble south, jdouble east, jdouble west,
                                                                           jint maxZoom, jboolean animate)
{
  m2::RectD r(mercator::FromLatLon(south, west), mercator::FromLatLon(north, east));
  frm()->ShowRect(r, maxZoom, animate, false /* useVisibleViewport */);
}

// static native void nativeSetCenter(double lat, double lon, int zoom, boolean animate);
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_OrbitBridge_nativeSetCenter(JNIEnv *, jclass, jdouble lat, jdouble lon,
                                                                            jint zoom, jboolean animate)
{
  frm()->SetViewportCenter(mercator::FromLatLon(lat, lon), zoom, animate);
}

// static native int nativeGetZoom();
JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_OrbitBridge_nativeGetZoom(JNIEnv *, jclass)
{
  return frm()->GetDrawScale();
}
}  // extern "C"
