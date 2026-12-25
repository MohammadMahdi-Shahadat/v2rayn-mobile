# v2rayN Mobile

نسخهٔ شخصی اندروید بر پایهٔ v2rayN ویندوز، برای Galaxy A52s 5G ‏(arm64-v8a، اندروید ۱۰ به بالا).

- منطق مسیریابی، DNS و قالب قانون‌ها: [2dust/v2rayN](https://github.com/2dust/v2rayN) نسخهٔ 8.0.6
- پایهٔ اندرویدی: [2dust/v2rayNG](https://github.com/2dust/v2rayNG) نسخهٔ 2.4.9
- هسته: Xray 26.12.22 از [2dust/AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)

این برنامه نسخهٔ تغییریافتهٔ آن دو پروژه است (دسامبر ۲۰۲۶) و مثل آن‌ها با مجوز GPL-3.0 منتشر می‌شود. متن مجوز در `LICENSE` است.

## ساخت APK در GitHub

۱. یک مخزن **خصوصی** بسازید و این پوشه را در شاخهٔ `main` بگذارید.

۲. در Settings ← Secrets and variables ← Actions این دو Secret را بسازید:

| نام | مقدار |
|---|---|
| `KEYSTORE_BASE64` | محتوای فایل `keystore-base64.txt` |
| `KEYSTORE_PASSWORD` | رمز کلید |

۳. در تب Actions، گردش‌کار **Build APK** را اجرا کنید. فایل نصبی در بخش Artifacts با نام `v2rayN-Mobile-arm64-v8a` است و گزارش SHA-256، apksigner و aapt2 کنار آن می‌آید.

بدون آن دو Secret هم APK ساخته می‌شود، ولی با کلید موقت؛ نسخه‌های بعدی روی آن نصب نمی‌شوند.

## کارهای گردش‌کار

| کار | چه می‌کند |
|---|---|
| Test, build and sign | تست‌ها با هستهٔ واقعی Xray، ساخت و امضای APK، بررسی با apksigner و aapt2 |
| Compare with v2rayN for Windows | خروجی مسیریابی و DNS را با خروجی خود کد v2rayN مقایسه می‌کند |
| VPN test on an Android 14 emulator | اتصال واقعی از VpnService، خراب شدن سرور، رفتن روی سرور بعدی، چرخش صفحه |

## ساخت روی کامپیوتر

JDK 21 و Android SDK ‏(platform 37.1) لازم است:

```
scripts/fetch.sh
./gradlew assembleRelease
```
