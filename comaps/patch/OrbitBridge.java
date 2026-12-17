package app.organicmaps.sdk;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;

/** Orbit's addition to the CoMaps SDK (see OrbitBridge.cpp). */
public final class OrbitBridge
{
  public interface ViewportListener
  {
    @Keep
    void onViewportChanged();
  }

  private OrbitBridge() {}

  public static native void nativeSetViewportListener(@Nullable ViewportListener listener);

  /** Mercator to screen pixels: px = mx*a[0] + my*a[2] + a[4], py = mx*a[1] + my*a[3] + a[5]. */
  public static native double[] nativeGetGtoP();

  public static native void nativeShowRect(double north, double south, double east, double west, int maxZoom,
                                           boolean animate);

  public static native void nativeSetCenter(double lat, double lon, int zoom, boolean animate);

  public static native int nativeGetZoom();
}
