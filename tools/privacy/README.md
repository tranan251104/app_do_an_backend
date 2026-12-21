# Mô hình lọc cục bộ của AnPay

Giai đoạn 3 chạy hai bộ phân loại averaged perceptron ngay trong JVM.
`LocalPrivacyModel` gán nhãn từng từ dựa trên cách viết, ngữ cảnh và nhãn trước.
`SensitiveValueModel` phân loại cụm giá trị có thể gồm nhiều từ, chữ số và dấu phân cách.
Bộ thứ hai bổ sung thông tin về hình dạng giá trị, đơn vị, dấu gán và ngữ cảnh. Mô hình dùng trọng số cố định ở mỗi lần chạy.
Không ghi câu chat vào tập huấn luyện, log hoặc bộ nhớ dùng chung.

- `PERSON` đánh dấu tên cần đối chiếu hoặc ẩn. `INTRODUCTION` đánh dấu tên
  trong phần giới thiệu, `POSSESSIVE` giúp thay cụm tên chính chủ cho đúng ngữ pháp.
- `SECRET` là nhãn bí mật chung. `PASSWORD`, `OTP`, `PIN`, `TOKEN`, `EMAIL`,
  `PHONE` và `ACCOUNT_NUMBER` đều chặn giá trị nhận diện được trước khi gọi dịch vụ
  bên ngoài. Định danh ví và UUID thuộc luồng che định danh được xử lý riêng.
- `TEXT`, `AMOUNT` và `DATE` mô tả nội dung, số tiền và ngày tháng.
  Dự đoán của bộ thứ hai không được xóa cảnh báo bí mật của bộ thứ nhất.
  Một nhãn ngày tháng không đủ để cho phép mã xác thực. Kiểm tra định dạng
  diễn ra trước mô hình cho cả tin nhắn lẫn bản nháp. Security Guard vẫn chỉ
  trả `ALLOW` hoặc `DENY`.
- Các kiểm tra định dạng liên hệ, mã, token và định danh vẫn độc lập.
  Backend chỉ truy vấn bằng ID trong phiên. Nếu đã che định danh chưa xác minh,
  backend không gửi công cụ và cũng từ chối lệnh tra cứu trả về.
- Điểm phân loại được nhân 100 và làm tròn. Khi suy luận, hệ thống tăng trọng số
  cho dấu tiếng Việt và ưu tiên bảo vệ chuỗi lạ, tên viết hoa khi các điểm gần nhau.
  Các biên điểm trong `LocalPrivacyModel` là tham số thực nghiệm, không phải xác suất.

## Tái tạo trọng số

Chạy từ thư mục backend bằng JDK 21. Maven biên dịch
[`TrainPrivacy.java`](../../src/test/java/vn/anpay/backend/ai/service/TrainPrivacy.java)
ở bước `test-compile`. Công cụ này chỉ chạy khi gọi `main` và không nằm trong JAR triển khai.
Trong PowerShell, đặt `JAVA_HOME` cho phiên hiện tại theo nơi cài JDK 21 trên máy.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'
.\mvnw.cmd test-compile
if ($LASTEXITCODE -ne 0) { throw 'Không biên dịch được công cụ huấn luyện.' }
& "$env:JAVA_HOME\bin\java.exe" -Xmx192m -cp "target/test-classes;target/classes" vn.anpay.backend.ai.service.TrainPrivacy
if ($LASTEXITCODE -ne 0) { throw 'Huấn luyện không thành công.' }
.\mvnw.cmd test
```

`synthetic.txt` là các mẫu gán nhãn giả lập và nhóm giá trị thay thế.
`TrainPrivacy` tạo 24.900 ví dụ từ tập này, ghi `src/main/resources/privacy-model.tsv`
và gọi `TrainSensitiveValues`. Bộ thứ hai tạo 11.760 ví dụ từ `values.txt`,
ghi `src/main/resources/privacy-values.tsv`. Mỗi mẫu dùng dấu ngoặc vuông để
đánh dấu giá trị. Các dòng `TEXT` là ví dụ không có giá trị nhạy cảm.
Hai bộ dùng seed cố định. Có thể chạy riêng `TrainSensitiveValues` khi chỉ
thay đổi tập thứ hai. Giữ cả hai tệp trọng số cùng phiên bản với mã Java.
Nếu thiếu một tệp hoặc phát hiện sai định dạng khi nạp, chat dừng với
`AI_PRIVACY_UNAVAILABLE` trước khi gọi AI. Chức năng ví khác không phụ thuộc mô hình.
Không dùng tin nhắn, thông tin đăng nhập hoặc dữ liệu khách hàng thật để huấn luyện.

## Phạm vi kiểm chứng

`SensitiveValueEvaluationTest` dùng hai tập tách khỏi quá trình huấn luyện.
`evaluation.txt` gồm 78 câu dùng trong phát triển. `holdout.txt` gồm 42 câu
dành cho đánh giá sau tinh chỉnh. Không thêm các câu này vào dữ liệu huấn luyện.
Kiểm thử báo riêng số mẫu gán đúng toàn bộ cụm và quyết định của chính sách
cục bộ. Ví dụ, gán nhầm token thành mật khẩu vẫn chặn đúng nhưng sai nhãn.
Câu chứa tên người khác phải bị từ chối hoặc che đúng toàn bộ tên và khóa công cụ.
Bộ hồi quy kiểm tra câu và dữ liệu thực sự chuyển đến OpenAI giả lập,
tách phiên, tên chính chủ, tên chưa xác minh, giá trị nhạy cảm và lỗi nạp mô hình.
Các ví dụ dùng khi tinh chỉnh không đại diện cho độ chính xác trên lưu lượng thực.
Mô hình nhỏ có thể bỏ sót tên, mật khẩu hoặc nhận nhầm số tiền. Nên đánh giá thêm
trên bộ dữ liệu độc lập đã khử định danh trước khi phát hành rộng rãi.
Không cấp quyền truy vấn dựa trên nhãn dự đoán.
