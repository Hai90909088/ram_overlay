# RamDaemon Overlay (Android APK — Độc lập hoàn toàn, không qua Termux)

Ứng dụng Android giao diện nút nổi kiểu GameGuardian tích hợp sẵn mã nguồn C của `ramdaemon` (`src/*.c`) trực tiếp trong APK thông qua Android NDK (`libramdaemon.so`).

## Tính năng nổi bật

- **Không cần Termux**: Toàn bộ mã nguồn C trong `src/` được biên dịch bằng NDK thành `libramdaemon.so` đóng gói ngay trong APK (`nativeLibraryDir`), kèm sẵn `sigs/fflpattern.txt` trong thư mục nội bộ của app (`filesDir`).
- **Tìm & chọn App ở tầng người dùng**: Nút **Tìm App** (màn hình chính) và **Chọn App** (trong menu nổi) dùng `PackageManager` (`QUERY_ALL_PACKAGES`) liệt kê toàn bộ ứng dụng đã cài kèm icon, thanh tìm kiếm theo tên/package và bộ lọc app hệ thống. Chạm 1 app để tự lấy PID, khởi động engine `libramdaemon.so` trong `filesDir`, đọc token xác thực và kết nối socket `@ramdaemon_sock_<pid>`.
- **Nút nổi cỡ lớn & Thanh kéo chỉnh kích thước (44–112 dp)**: Mặc định nút nổi được phóng to lên `68 dp`, có thanh trượt (`SeekBar`) ở cả màn hình chính lẫn tab **Kết nối** trong menu nổi để kéo thay đổi kích thước theo thời gian thực.
- **Giữ đè nút nổi 1 giây — Thanh tốc độ Trái / Phải**: Giữ đè nút nổi `1 giây` để hiện 2 nút **◀ / ▶** ngay hai bên nút nổi. Mặc định **`1x`**, bấm phải tăng lần lượt **`1.5 → 2 → 3 → 4 → 5`**, bấm trái giảm lần lượt xuống **`1 → 0.5 → 0.1`**. Có thể gán địa chỉ RAM Speed từ tab **Kết quả** hoặc **Kết nối** để tự động đóng băng tốc độ vào game.
- **Nút nổi kéo thả & Menu 5 tab**:
  1. **Tìm (`scan` / `next`)**: 10 kiểu dữ liệu (`i8`..`f64`, `FLOAT16`, `BIGDOUBLE`, `OBSCURED_*`) & lọc 9 vùng nhớ, hỗ trợ `all` (unknown), `--changed`, `--unchanged`, `--increased`, `--decreased`, `undo`, `reset`.
  2. **Kết quả (`results`)**: Danh sách địa chỉ + giá trị hiện tại; hỗ trợ sửa nhanh 150 kết quả đầu tiên, chạm để đóng băng (`freeze_add` + `freeze_start`), ghi giá trị (`write`), hoặc copy địa chỉ.
  3. **Freeze**: Quản lý danh sách đóng băng và bật/tắt vòng lặp ghi nền 50ms.
  4. **AOB / Sig**: Nút preset `@sigs/fflpattern.txt` từ thư mục nội bộ app, cùng `aob`, `ctx`, `block`, `siggen`, `maps`.
  5. **Kết nối**: Ô nhập Package Name + nút **Lấy PID**, thanh trượt kích thước nút nổi, tự Start/Stop/Ping engine nội bộ.

## Build ra file `.apk`

1. **Android Studio / Gradle**: Mở thư mục `android-app/` (cài sẵn NDK + CMake trong SDK Manager) -> **Build > Build Bundle(s) / APK(s) > Build APK(s)** hoặc chạy `gradle assembleRelease` (đã bật R8 rút gọn & làm rối mã nguồn).
2. **GitHub Actions & Releases**: Push repo lên GitHub, workflow `.github/workflows/build-apk.yml` sẽ tự động build bản **Release R8** (`RamDaemon-Overlay-r8-release.apk`) và đăng thẳng lên mục **GitHub Releases**.
