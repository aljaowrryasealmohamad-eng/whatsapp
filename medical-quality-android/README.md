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
