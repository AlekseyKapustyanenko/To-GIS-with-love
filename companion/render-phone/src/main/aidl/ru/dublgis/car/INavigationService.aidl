// Копия интерфейса движка Android Auto из 2GIS (ru.dublgis.car.NavigationService, процесс :androidauto_engine).
// Порядок методов = коды транзакций 1..24 — НЕ МЕНЯТЬ.
package ru.dublgis.car;

import ru.dublgis.car.ICarServiceCallback;
import android.content.Intent;
import android.graphics.Rect;
import android.view.Surface;

interface INavigationService {
    void registerCallback(ICarServiceCallback cb);                 // 1
    void carServiceStarted();                                      // 2
    void carServiceResumed();                                      // 3
    void carServicePaused();                                       // 4
    void carServiceStopped();                                      // 5
    void carServiceDestroyed();                                    // 6
    void setIntent(in Intent intent);                              // 7
    void setDarkMode(boolean dark);                                // 8
    boolean getIsNavigating();                                     // 9
    void enableAutoDrive();                                        // 10
    boolean autoDriveEnabled();                                    // 11
    void configurationChanged(boolean z);                          // 12
    void setSurface(boolean available, in Surface surface, int width, int height, int dpi); // 13
    void setVisibleArea(in Rect rect);                             // 14
    void setStableArea(in Rect rect);                              // 15
    void onFling(float vx, float vy);                              // 16
    void onScale(float focusX, float focusY, float factor);        // 17
    void onScroll(float dx, float dy);                             // 18
    void clicked(String a, String b, String c);                    // 19
    void itemsVisible(String a, int b, int c);                     // 20
    void setCarContext();                                          // 21
    void clearCarContext();                                        // 22
    void navigationStoppedByOtherApp();                            // 23
    void finishService();                                          // 24
}
