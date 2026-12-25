# Quy tắc giữ lại cho bản release (isMinifyEnabled/isShrinkResources = true).
# Mục tiêu: rút gọn và đổi tên lớp/hàm thành ký tự vô nghĩa để khó dịch ngược bằng Apktool,
# nhưng không được xoá/đổi tên những gì bị gọi qua AIDL, reflection hay thư viện ngoài cần đúng tên.

# Giữ thông tin dòng để đọc được log lỗi (stack trace) của bản release khi cần, ẩn tên tệp gốc.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# AIDL (IInputService) sinh ra các lớp Stub/Proxy được gọi qua Binder bằng tên cố định.
-keep class com.autodraw.app.shizuku.** { *; }
-keep interface com.autodraw.app.shizuku.** { *; }

# Shizuku dùng Binder/reflection nội bộ, giữ nguyên toàn bộ gói của nó.
-keep class rikka.shizuku.** { *; }
-keep interface rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**

# ML Kit (nhận diện chủ thể ảnh) tải lớp bằng tên động nội bộ qua GMS.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# AccessibilityService: hệ thống gọi theo tên khai báo trong AndroidManifest.xml,
# AGP tự giữ các lớp này, dòng dưới chỉ để chắc chắn không bị đổi tên.
-keep class com.autodraw.app.service.AutoDrawService { *; }

# Annotation/Signature cần giữ để Kotlin reflection (nếu có) và generic AIDL hoạt động đúng.
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
