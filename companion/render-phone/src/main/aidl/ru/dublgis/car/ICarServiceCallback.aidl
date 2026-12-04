// Копия колбэка, который движок 2GIS вызывает у CarService. Порядок = коды 1..20 — НЕ МЕНЯТЬ.
package ru.dublgis.car;

interface ICarServiceCallback {
    void screenPush(String a, String b, String c);       // 1
    void screenInvalidate(String a, String b, String c); // 2
    void screenPop(String a);                            // 3
    void screenPopTo(String a);                          // 4
    void screenPopToRoot(String a);                      // 5
    void screenRemove(String a);                         // 6
    void startNavigation();                              // 7
    void stopNavigation();                               // 8
    void showToast(String text, boolean longDuration);   // 9
    void showAlertOrToast(String a);                     // 10
    void showAlert(String a);                            // 11
    void showCloseButtonAlert(String a);                 // 12
    void hideAlert(int id);                              // 13
    void callNumber(String number);                      // 14
    void crashMessage(String title, String message);     // 15
    void updateTrip(String json);                        // 16
    float getDensity();                                  // 17
    void putBitmapFromRemote(String key, in byte[] png); // 18
    void continueCarMessage();                           // 19
    void finishCarApp();                                 // 20
}
