# متصفح منظومة — Monzoma Browser

متصفح أندرويد عربي RTL: كل تاب هوية مستقلة (كوكيز/جلسة/تخزين معزولة
بـGeckoView contextId) ولكل هوية دولة/IP خروج حقيقي يتبدل أثناء الوقوف
عليها في ثوانٍ، دون تأثر بقية الهويات، وبوابة fail-closed لا تسقط
للمباشر عند فشل المخرج.

- الحزمة: `me.gomaaintelligence.browser`
- الأساس: مشتق من ColAI (Apache 2.0، انظر LICENSE.md وATTRIBUTIONS.md)
  بعد حذف الإعلانات وArena والحاوية المشتركة من الجذور.
- المعمارية والأدلة: `../research-2026-12-28/` و`../BUILD-2026-12-28.md`
  و`../spikes/` في مشروع التطوير.
- البناء: `./gradlew testDebugUnitTest assembleDebug`
  بناء release يفشل صراحة بلا مفتاح توقيع أحمد
  (KEYSTORE_FILE + KEYSTORE_PASSWORD + KEY_ALIAS + KEY_PASSWORD)؛
  لا توقيع debug صامت أبدًا.
- حارس CI: `bash scripts/ci-guard.sh` يمنع عودة الإعلانات/التتبع/
  الحاوية المشتركة/الترحيل المدمر/التوقيع الصامت.
- لا حساب ولا خادم مستخدمين في النسخة الأولى؛ البيانات محلية،
  والنسخ الاحتياطي السحابي التلقائي معطّل.
