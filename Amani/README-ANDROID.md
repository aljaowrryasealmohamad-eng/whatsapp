# أرجوان الخير — تطبيق Android POS

مشروع Android مستقل داخل مجلد `Amani/`، مبني باستخدام Kotlin وJetpack Compose وMaterial 3 وRoom، مع واجهة عربية RTL وتخزين محلي Offline-First.

- اسم التطبيق الظاهر: أرجوان الخير
- applicationId: `com.alaseelpro.amani`
- اسم مشروع Gradle: `ArjwanAlkhairPOS`
- قاعدة البيانات المحلية: `amani_pos.db`
- Android: minSdk 26 / compileSdk 35 / targetSdk 35
- البناء: JDK 17 وGradle 8.9 وAndroid SDK Platform 35

أمر البناء من جذر المستودع: `gradle -p Amani :app:assembleDebug`.
