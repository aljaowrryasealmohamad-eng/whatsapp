# Amani POS — Android

مشروع Android مستقل داخل هذا المجلد، مبني باستخدام Kotlin وJetpack Compose وMaterial 3 وRoom، مع واجهة عربية RTL وتخزين محلي Offline-First.

- applicationId: `com.alaseelpro.amani`
- قاعدة البيانات: `amani_pos.db`
- Android: minSdk 26 / compileSdk 35 / targetSdk 35
- البناء: JDK 17 وGradle 8.9 وAndroid SDK Platform 35

أمر البناء من جذر المستودع: `gradle -p Amani :app:assembleDebug`.

المشروع لا يستبدل ملفات مشروع WhatsApp في جذر المستودع.
