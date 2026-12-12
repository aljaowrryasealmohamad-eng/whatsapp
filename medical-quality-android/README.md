# تطبيق إدارة الجودة الطبية — Android

تطبيق Android أصلي بـ Kotlin يعرض لوحة الإدارة الحية داخل WebView واحد، مع جلسة خادمية محفوظة في مخزن WebView فقط وقفل محلي اختياري عبر BiometricPrompt.

## عقد الاتصال المعتمد

- لوحة الإدارة: `https://YOUR-RENDER-DOMAIN.onrender.com/admin/`
- الأصل الوحيد الموثوق: `https://YOUR-RENDER-DOMAIN.onrender.com`
- يجب استبدال `YOUR-RENDER-DOMAIN` باسم مضيف Render الإنتاجي قبل التوزيع. لا يوجد عنوان إنتاجي فعلي ضمن هذا المستودع، لذلك لم يتم تخمينه.
- الروابط ذات الأصول الأخرى تفتح في متصفح النظام.

## الجلسة والحماية المحلية

يقبل WebView ملفات الارتباط ويُبقيها في CookieManager مع DOM Storage وDatabase Storage. لا يقرأ التطبيق `qualityhub_session` أو `qualityhub_csrf` ولا ينسخهما إلى Kotlin أو SharedPreferences. جلسة الخادم مدتها ثماني ساعات وفق العقد المقدم؛ القفل الحيوي طبقة محلية مستقلة ولا ينشئ جلسة خادمية أو يمددها.

يتطلب الجهاز وسيلة مصادقة مدعومة من `BIOMETRIC_STRONG | DEVICE_CREDENTIAL`. عند عدم توفرها، لا يتجاوز التطبيق القفل بصمت.

## الوسائط وNative Bridge

لا تُمنح أذونات WebView إلا لطلبات الكاميرا/الميكروفون القادمة من الأصل الموثوق وبعد موافقة أذونات Android Runtime. الجسر يستخدم `WebViewCompat.addWebMessageListener` مع قيد الأصل والإطار الرئيسي، ويستقبل:
- `{"type":"setAudioRoute","route":"speaker"}` أو `"earpiece"`
- `{"type":"onCallStateChanged","active":true}`

هذه واجهة هيكلية لاستقبال أحداث المرحلة الثانية؛ لا يدّعي التطبيق أن واجهة الويب الحالية ترسل هذه الرسائل بالفعل. يجب أن يرسل الطرف الويب JSON عبر `window.AndroidBridge.postMessage(...)` عند اعتماد التكامل.

## التحقق الآلي

يعمل Workflow الخاص بالمشروع عند تعديل هذا المجلد أو عند تشغيله يدوياً، ويشغّل اختبارات الوحدة ثم يبني ويرفع APK.

## البناء محلياً

يتطلب JDK 17 وAndroid SDK Platform 35 وGradle 8.11.1:

```bash
cd medical-quality-android
gradle --no-daemon :app:assembleDebug
gradle --no-daemon :app:testDebugUnitTest
```

ناتج APK: `app/build/outputs/apk/debug/app-debug.apk`.

## النطاق

لا يتضمن هذا المشروع تعديلات على خادم الجودة الطبية أو API أو Service Workers أو إعدادات Render. ولا ينقل Cookie إلى طبقة Kotlin أو تخزين التطبيق.


## Native call integration (review branch)

- `AndroidBridge` accepts only exact JSON schemas from the trusted origin and main frame:
  - `{"type":"onCallStateChanged","active":true|false}`
  - `{"type":"setAudioRoute","route":"speaker"|"earpiece"}`
- `CallAudioController` snapshots the previous audio mode/device, selects the speaker by default, supports Android 12+ communication-device routing, uses the legacy speakerphone API only below Android 12, and restores the previous route on cleanup.
- `CallForegroundService` is started only after the call-active event and the Android microphone permission check. It declares the microphone foreground-service type and shows a persistent notification with an end-call action.
- The native speaker control is displayed only while the call is active.
- The local biometric gate remains enabled. During an active call, background/foreground transitions do not prompt over the ongoing call; the lock is reconsidered on resume after the call has ended.
- The trusted page receives `native-container-ready` after it finishes loading. The web application must listen for this event and hide only its PWA-install UI inside the native shell. No web/API/Render files are changed in this branch.

### Web-side event contract still required

The web call implementation must send the two JSON bridge messages above from the main frame of the trusted origin:
- Set `active:true` only when the call is actually connected and media tracks are live.
- Set `active:false` on hang-up, decline, cancellation, terminal failure, or final disconnect (not on a transient reconnect attempt).
- Listen for `native-call-end-requested` to perform the real WebRTC/application hang-up.
- Listen for `native-container-ready` and hide only the PWA install button/instructions in the native shell. Do not disable Service Worker or PWA update behavior.

The native notification action can request a web hang-up, but cannot terminate the remote WebRTC session by itself if the web app does not implement that event listener.

### Device validation required before release

CI unit tests and APK compilation do not prove WebRTC microphone uplink, remote playback, routing, Bluetooth handoff, lock-screen continuity, or background behavior. Those require two physical Android devices and a real call. Record the device models/Android versions and results for each scenario before declaring field validation complete.
