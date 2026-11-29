# أرجوان الخير — تطبيق Android POS

مشروع Android مستقل داخل مجلد `Amani/`، مبني باستخدام Kotlin وJetpack Compose وMaterial 3 وRoom، مع واجهة عربية RTL وتخزين محلي Offline-First.

- اسم التطبيق الظاهر: أرجوان الخير
- applicationId: `com.alaseelpro.amani`
- اسم مشروع Gradle: `ArjwanAlkhairPOS`
- قاعدة البيانات المحلية: `arjwan_alkhair_pos.db`
- Android: minSdk 26 / compileSdk 35 / targetSdk 35
- البناء: JDK 17 وGradle Wrapper 8.9 وAndroid SDK Platform 35

من جذر المستودع:
```bash
./Amani/gradlew -p Amani :app:assembleDebug
```

ينتج APK الاختبار في:
`Amani/app/build/outputs/apk/debug/app-debug.apk`
