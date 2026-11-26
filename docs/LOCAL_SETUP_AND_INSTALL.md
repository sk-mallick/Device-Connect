# Installation & Local Wi-Fi Setup Guide

## 1. Installing the Two Applications

| Application | APK File | Package ID | Install On |
| --- | --- | --- | --- |
| **Device Connect Admin** | `distribution/Device-Connect-Admin.apk` | `com.deviceconnect.admin` | Administrator's Android phone |
| **Device Connect Client** | `distribution/Device-Connect-Client.apk` | `com.deviceconnect.client` | Each Client Android phone (or share directly from inside Admin app!) |

### Installing Admin First (Recommended Workflow)
1. Copy `Device-Connect-Admin.apk` onto the Admin phone and install it (enable "Install unknown apps" for your file manager if prompted).
2. Open **Device Connect Admin** and sign in (debug build default password: **`454`**; change it immediately under **Settings -> Change Admin Password**).
3. To install the Client app on other Android phones **without a laptop or website**:
   - In **Device Connect Admin**, scroll to **Client App Distribution**.
   - Tap **`Share APK`** (via Quick Share, Bluetooth, WhatsApp, or Nearby Share) OR tap **`Download`** to save `Device-Connect-Client.apk` to your `Downloads` folder.
   - On each Client phone, open the received APK and approve Android's standard installation prompt.

---

## 2. Local Wi-Fi Setup (No Laptop, No Internet Required)

1. Connect both the **Admin phone** and the **Client phone(s)** to the **same Wi-Fi network** (or turn on Mobile Hotspot on the Admin phone and connect Client phones to that Hotspot).
2. In **Device Connect Admin**, tap **`Start Server`**.
   - Status changes to **`Running`** and displays the local address (e.g. `http://192.168.1.34:8448`).
   - An ongoing notification keeps the server running even when you minimize the Admin app.
3. Tap **`Pair Device`** in Admin to display a single-use **QR code** and 8-character manual pairing code (valid for 10 minutes).
4. On the **Client phone**, open **Device Connect Client**:
   - Complete **Permissions Setup** (Camera, Microphone, Location, Notifications).
   - Tap **`Scan Pairing QR Code`** and scan the Admin screen.
   - *(Fallback)*: If your Wi-Fi allows mDNS, the Client automatically detects the Admin server (`Local Admin Found on Wi-Fi`) — tap **`Use`** and enter the 8-character pairing code manually.
5. The Client immediately appears **Online** in **Device Connect Admin**.

### Troubleshooting Local Wi-Fi
- **Router Client / AP Isolation**: Some public or guest Wi-Fi routers block device-to-device traffic ("AP Isolation"). Disable AP Isolation in router settings, or use the Admin phone's **Wi-Fi Hotspot** for direct local operation.
- **IP Address Changed**: If the Admin phone switches Wi-Fi networks, stop and start the server to refresh the bound IP address and NSD advertisement.
- **Offline Maps**: Live GPS latitude, longitude, accuracy, speed, and timestamps work 100% offline over Wi-Fi. Downloading map tiles via **Open Maps** requires internet access on the Admin phone.

---

## 3. Secure Release Signing Instructions

Never commit `.jks` keystores or signing passwords to Git.

1. Generate a keystore locally:
   ```bash
   keytool -genkey -v -keystore device-connect-release.jks \
     -keyalg RSA -keysize 2048 -validity 10000 -alias deviceconnect
   ```
2. Build unsigned release APKs:
   ```powershell
   .\gradlew.bat :client-app:assembleRelease
   # Copy signed client release APK into admin-app/src/main/assets/distribution/Device-Connect-Client.apk
   .\gradlew.bat :admin-app:assembleRelease
   ```
3. Sign both release APKs with Android SDK `apksigner`:
   ```bash
   apksigner sign --ks device-connect-release.jks --out Device-Connect-Client-release.apk client-app/build/outputs/apk/release/client-app-release-unsigned.apk
   apksigner sign --ks device-connect-release.jks --out Device-Connect-Admin-release.apk admin-app/build/outputs/apk/release/admin-app-release-unsigned.apk
   ```
   *(In release builds of `Device Connect Admin`, `BuildConfig.DEBUG == false`, so `454` is disabled and the administrator is required to set a strong 10+ character password on first launch.)*
