# Prince Telegram Backup

Google Photos-এর মতো অ্যান্ড্রয়েড অ্যাপ: ছবি, ভিডিও ও অডিও নিজের Telegram
অ্যাকাউন্টে (TDLib) অরিজিনাল কোয়ালিটিতে ব্যাকআপ হয়, ফোল্ডার / তারিখ /
জায়গা / মুখ (face) অনুযায়ী ফিল্টার করা যায়। বিস্তারিত পরিকল্পনা ও
ভার্সন ইতিহাস: [PLAN.md](PLAN.md)

- বর্তমান ভার্সন: **0.4.7** (versionCode 11), arm64-v8a, Android 10+ (minSdk 29)
- Kotlin + Jetpack Compose, Room, WorkManager, ML Kit face detection,
  TensorFlow Lite embedding মডেল (অন-ডিভাইস, মুখের ডেটা ফোনের বাইরে যায় না)
- Telegram `api_id` / `api_hash` কোডে নেই — অ্যাপের প্রথম চালুতে ইউজার নিজে বসায়

## APK বানানো (GitHub Actions)

প্রতিটা push-এ (main) আর হাতে চালালে (Actions → Build APK → Run workflow)
APK তৈরি হয়ে ওই রানের **Artifacts**-এ পাওয়া যাবে। `v*` ট্যাগ push করলে
APK GitHub **Release**-এও উঠবে।

### সাইনিং — জরুরি

Release keystore এই রিপোতে **নেই** এবং কখনো commit করা যাবে না।

- সাইনিং সিক্রেট না থাকলে Actions **debug APK** বানায়। সেটা ইনস্টল হয়,
  কিন্তু সিগনেচার আলাদা বলে আগের release-সাইন করা অ্যাপের ওপরে আপডেট
  হিসেবে ইনস্টল হবে না (আনইনস্টল লাগবে, ডেটা/লগইন যাবে)।
- একই keystore দিয়ে সাইন করা release APK চাইলে রিপোর
  Settings → Secrets and variables → Actions-এ এই সিক্রেটগুলো বসাতে হবে:
  `KEYSTORE_BASE64` (keystore ফাইলের base64), `KEYSTORE_PASSWORD`,
  `KEY_ALIAS`, `KEY_PASSWORD`। তখন Actions নিজে থেকেই signed release
  APK বানাবে, যা পুরনো অ্যাপের ওপরে আপডেট হিসেবে ইনস্টল হবে।

## লোকাল বিল্ড

```bash
bash scripts/fetch-model.sh   # ফেস মডেল নামায়, SHA-256 যাচাই করে
cd android
./gradlew assembleDebug       # অথবা assembleRelease (keystore থাকলে)
```

মডেল বাইনারি (`intel0095_float32.tflite`, ৪.৫ MB) রিপোতে রাখা হয়নি;
`scripts/fetch-model.sh` pinned upstream থেকে নামিয়ে হ্যাশ মিলিয়ে
`android/app/src/main/assets/models/`-এ বসায়, ফলে APK-তে মডেল
আগের মতোই বান্ডল থাকে। Gradle wrapper jar-ও রিপোতে নেই — Android
Studio খুললে তৈরি হয়ে যাবে, CI-তে setup-gradle ব্যবহার হয়।

Release বিল্ডের জন্য `keystore/keystore.properties` লাগবে
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) — এই ফোল্ডার
`.gitignore`-এ আছে।
