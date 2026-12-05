# أرجوان الخير — Windows Desktop

مشروع Windows مستقل داخل المستودع نفسه. لا يعدّل هذا المشروع ملفات تطبيق Android ولا يشارك Gradle module الخاص به.

## نسختا Windows

يُختار الدور عبر Gradle property:

- `-PappRole=mainHub` — «أرجوان الخير»، النقطة الرئيسية P01، خادم مباشر على `0.0.0.0:8765`.
- `-PappRole=branchPos` — «فرع أرجوان الخير»، إقران عبر كود `POSLINK://`، ومزامنة دورية كل 30 ثانية.

## البناء

يتطلب Windows 10/11 64-bit وJDK 17. يجب تمرير بصمة Room v16 المولدة من مشروع Android حتى تكون قاعدة Windows قابلة للفتح بواسطة Room على Android:

```powershell
.\Amani\gradlew.bat -p Amani :app:compileMainHubDebugKotlin
```

Workflow `.github/workflows/amani-windows.yml` يستخرج بصمة `PosDatabase_Impl` وعبارات `CREATE TABLE`/`CREATE INDEX` من Room نفسه إلى مورد البناء، ثم يبني النسختين ويختبر AES-GCM وPOSLINK وPING وMASTER_SNAPSHOT وتصدير/استعادة SQLite.

للبناء اليدوي بعد توفير `roomSchemaIdentityHash`:

```powershell
.\Amani\gradlew.bat -p Amani\windows -PappRole=mainHub -ProomSchemaIdentityHash=<ROOM_HASH> clean packageDistributionForCurrentOS
.\Amani\gradlew.bat -p Amani\windows -PappRole=branchPos -ProomSchemaIdentityHash=<ROOM_HASH> clean packageDistributionForCurrentOS
```

## قاعدة البيانات

- الرئيسي: `%USERPROFILE%\Documents\ArjwanAlkhair\arjwan_master.db`
- الفرع: `%USERPROFILE%\Documents\ArjwanAlkhair\arjwan_branch.db`

الملف مبني على مخطط Room version 16، مع `room_master_table` identity hash المأخوذ من كود Android المولد. تدعم الواجهة تصدير واستعادة ملف SQLite، وتتحقق من الإصدار والبصمة ودور قاعدة البيانات قبل الاستعادة.

**تنبيه حول أسماء الجداول:** Room في Android لا يستخدم أسماء الجمع لبعض الكيانات. الأسماء الفعلية هي `ProductEntity`, `CustomerEntity`, `CustomerLedgerEntity`, `InvoiceEntity`, `InvoiceItemEntity`, `LocalSettingsEntity`, و`SyncOutboxEntity`. الجداول الأخرى تحمل الأسماء الصريحة `branches`, `suppliers`, `purchases`, `purchase_items`, `supplier_ledger`, `expenses`, و`issued_reports`. Windows يطابق أسماء Android الفعلية حتى لا يتعذر فتح الملف على الهاتف.

## القناة المشفرة

- التشفير: `AES/GCM/NoPadding`, مفتاح 256-bit، IV بطول 12 بايت، وGCM tag بطول 128-bit.
- AAD: `channelId|senderPointCode|targetPointCode|packetId`.
- Base64 القياسي للمفتاح وIV والنص المشفر، وURL-safe Base64 بدون padding لرمز النقل، كما في Android.
- JSON wire models: `SyncPacket`, `EncryptedEnvelope`, `PairingConfig`.
- HTTP actions: `PING`, `PUSH_ENVELOPES`, `PULL_ENVELOPES`, `ACK_ENVELOPES`.
- رمز الإقران: `POSLINK://` بنفس JSON/Base64 format في Android.

في وضع MainHub يرسل الخادم `MASTER_SNAPSHOT` مشفراً، ويتحقق من تسجيل الفرع وصلاحيته. يحجب `costPrice` والموردين عند عدم منح صلاحية المشتريات. في وضع BranchPos يستقبل Windows اللقطة، يطبق بيانات الأصناف والعملاء وإعدادات المنشأة والضريبة والشعار، ثم يرسل عناصر `sync_outbox` المسموح بها.

## حدود المرحلة الحالية

هذه مرحلة تأسيس وربط القناة وقاعدة البيانات. واجهات البيع والعملاء والمخزون والمشتريات والتقارير موجودة كمدخلات أولية فقط ولم تُنقل وظائف Android الكاملة إليها بعد. لا تعتمد النسخة تجارياً قبل اكتمال نقل الوحدات واختبارها على أجهزة Windows وAndroid فعلية.
