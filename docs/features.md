# Tính năng và luồng sản phẩm

Tài liệu mô tả những gì TỚI 1.3.6 làm được cho Rider, Driver và quản trị viên.
Kiến trúc nằm ở [architecture.md](architecture.md); cách chạy demo ở
[demo-runbook.md](demo-runbook.md).

## 1. Tổng quan tính năng

| Nhóm | Rider | Driver |
|---|---|---|
| Tài khoản | Đăng ký/đăng nhập bằng email hoặc số điện thoại, refresh token, logout | Như Rider; phải được admin duyệt mới vào được luồng tài xế |
| Bản đồ & vị trí | Bản đồ OSM, GPS thật, tìm địa chỉ Nominatim, điểm đến gần đây | Bản đồ toàn màn hình, chia sẻ vị trí bằng foreground service |
| Đặt chuyến | 3 hạng xe, quote khoá giá 5 phút, mã ưu đãi, thêm điểm dừng, đặt ngay hoặc hẹn 15/30/60 phút | Nhận offer (kể cả khi app ở nền), nhận/từ chối |
| Trong chuyến | Theo dõi tài xế và ETA, PIN đón khách, chat, gọi tổng đài, huỷ trước khi bắt đầu | Chỉ đường có giọng nói, xác minh PIN, bắt đầu/hoàn thành, chat, gọi tổng đài, báo không đón được khách |
| Thanh toán | Tiền mặt; thanh toán online qua cổng sandbox nội bộ (khi bật) | Xác nhận "Đã thu tiền mặt" |
| Sau chuyến | Hoá đơn, đánh giá 1–5 sao + tip, lịch sử, membership | Thu nhập (gross/hoa hồng/thuế/net), lịch sử theo chuyến, điểm đánh giá |

Quản trị viên chỉ có API (header `X-Identity-Admin-Key`): tạo, duyệt, khoá/mở
tài khoản. Bảng giá, promo, hạng thành viên và TTL offer là cấu hình triển khai.

## 2. Luồng Rider

### 2.1 Đăng nhập và vai trò

Access token sống 15 phút, refresh token 30 ngày và xoay vòng mỗi lần dùng.
Logout thu hồi phiên và xoá token cục bộ. Sai mật khẩu 5 lần trong 15 phút bị khoá
tạm. Vai trò do server quyết; app chọn giao diện Rider hoặc Driver theo token.

### 2.2 Trang chủ, bản đồ và tìm điểm đến

- Bản đồ MapLibre + OpenFreeMap, điểm đón lấy từ GPS thật. Khi chưa cấp quyền,
  GPS tắt hoặc timeout, app hiện trạng thái tương ứng và không bịa toạ độ.
- Ô tìm kiếm gọi Nominatim (`countrycodes=vn`, tiếng Việt, tối đa 5 kết quả,
  timeout 5 s); có reverse geocode để hiện địa chỉ dễ đọc.
- 5 điểm đến gần nhất được lưu trên máy và hiện khi ô tìm kiếm trống.
- Nếu Rider có chuyến hẹn giờ đang chờ, Trang chủ hiện thẻ chuyến kèm nút huỷ.

### 2.3 Quote, hạng xe, điểm dừng, ưu đãi

- `POST /quotes` là nguồn giá duy nhất: server tính theo hạng xe, quãng đường và
  thời gian từ Valhalla, surge, promo và membership; trả breakdown cộng dồn.
- Hạng xe `MOTORBIKE` / `CAR` / `LARGE_CAR`; đổi hạng thì quote lại.
- **Điểm dừng:** nút "+ Thêm điểm dừng" cho phép thêm một điểm dừng trung gian
  (backend chấp nhận tối đa 2); giá tính theo toàn tuyến và màn chuyến hiển thị
  điểm dừng.
- **Mã ưu đãi:** nhập `TOI20` hoặc `XEMAY15` ở màn xác nhận; server kiểm tra mã
  và trả dòng giảm giá. Mã sai trả `400 PROMO_INVALID`.
- Phương thức đặt chuyến là tiền mặt; Thẻ/Ví hiện nhưng bị tắt.
- Quote hết hạn (5 phút) thì nút đặt xe bị chặn cho tới khi quote lại.

### 2.4 Đặt chuyến ngay hoặc hẹn giờ

- **Đặt ngay:** `POST /rides` kèm `quoteId`, hạng xe, phương thức, promo, điểm
  dừng và idempotency key. Trip kiểm tra quote (chủ sở hữu, hạn, toạ độ, hạng,
  promo, route hash, phiên bản bảng giá) rồi đóng băng đúng snapshot. Bấm lại hoặc
  retry không tạo chuyến thứ hai.
- **Hẹn giờ:** chọn Bây giờ / 15 / 30 / 60 phút. App gọi `POST /rides/scheduled`;
  worker của Trip tự tạo chuyến và bắt đầu matching khi đến giờ, kể cả khi app đã
  đóng (giá tính lại tại thời điểm điều phối). Danh sách `GET /rides/scheduled`,
  huỷ bằng `POST /rides/scheduled/{id}/cancel`. Server chấp nhận thời điểm cách
  hiện tại từ 5 phút tới 24 giờ.

### 2.5 Chờ tài xế

Màn chờ hiển thị đồng hồ mm:ss tính từ `createdAt` của server và nút huỷ luôn
hiện. Lỗi chỉ hiện khi server trả `MATCH_FAILED`. Rider chưa thấy tên/biển số tài
xế cho tới khi tài xế nhận chuyến.

### 2.6 Chuyến đang diễn ra

- Bản đồ vẽ điểm đón/dừng/trả, route Valhalla và vị trí tài xế
  (`GET /rides/{id}/driver-location`). Thiếu vị trí thì ẩn marker, không nội suy.
- Thẻ tài xế lấy từ `GET /rides/{id}/driver-profile` (tên, xe, biển số, điểm đánh giá).
- ETA "Tài xế còn ~N phút"; ẩn khi vị trí tài xế cũ hơn 2 phút.
- **PIN đón khách:** 6 chữ số, hạn 30 phút; Rider đọc PIN cho tài xế.
- **Chat** với tài xế; **gọi tổng đài** mở trình quay số tới hotline TỚI, không lộ
  số điện thoại hai bên.
- **Huỷ chuyến** trước khi bắt đầu, có hộp thoại xác nhận theo trạng thái; sau khi
  huỷ, nút Back không quay lại màn chuyến cũ. Không áp phí huỷ.

### 2.7 Kết thúc, hoá đơn, đánh giá

- Ngay sau khi chuyến hoàn thành, Rider thấy màn hoàn tất với phần đánh giá 1–5
  sao và tip. Mỗi chuyến một đánh giá; gửi lại cùng nội dung trả kết quả cũ, khác
  nội dung trả `RATING_CONFLICT`.
- Hoá đơn (`GET /rides/{id}/receipt`) gồm cước, giảm giá promo, giảm giá thành
  viên (dòng riêng), thuế, tip, tổng và trạng thái thanh toán. Chuyến tiền mặt chỉ
  hiện "Đã thu tiền mặt" sau khi tài xế xác nhận; chuyến trả online hiện "Đã thanh
  toán online".
- Lịch sử `GET /rides` phân trang bằng cursor; mở lại hoá đơn và đánh giá. "Đặt
  lại" giữ điểm đến/điểm dừng và quote lại.

### 2.8 Membership

Thẻ membership trong tab Tài khoản đọc `GET /membership/me`: hạng hiện tại, quyền
lợi, thống kê 30 ngày và tiến độ lên hạng. Hạng được tính lại khi chuyến hoàn
thành và khi tài xế xác nhận đã thu tiền mặt. Công thức ở mục 4.

### 2.9 Khôi phục sau khi app bị đóng

App chỉ lưu tham chiếu (tài khoản, chuyến đang mở), không lưu trạng thái nghiệp
vụ. Khi mở lại, app đọc `/rides/active` rồi hiển thị đúng màn; chuyến đã kết thúc
thì về Trang chủ.

## 3. Luồng Driver

### 3.1 Duyệt tài khoản và hồ sơ

- Driver tự đăng ký ở trạng thái chờ duyệt; app hiện màn chờ và backend trả
  `403 DRIVER_NOT_APPROVED` cho mọi API tài xế. Admin duyệt bằng
  `POST /auth/accounts/{id}/approve`; tài xế đăng nhập lại để token mang claim mới.
- Header Trang chủ hiện tên và biển số từ `GET /driver/profile`. Hồ sơ xe nằm ở
  Driver service (`display_name`, `vehicle_model`, `vehicle_color`, `vehicle_plate`).

### 3.2 Online và chia sẻ vị trí

- Nút "Bắt đầu nhận chuyến" cần quyền vị trí, GPS bật và backend phản hồi. Khi
  online, foreground service lấy fix GPS mới mỗi 15 s (kể cả khi đứng yên) để tài
  xế luôn nằm trong cửa sổ freshness 60 s của Matching.
- Trong lúc chờ fix mới, màn hình hiện "Đang cập nhật vị trí" kèm hướng dẫn kiểm
  tra GPS/mạng thay vì báo đang nhận chuyến với vị trí đã cũ.
- Nếu server báo phiên chia sẻ vị trí không còn hợp lệ (409), app tự khôi phục
  phiên một lần. "Tạm dừng nhận chuyến" đưa tài xế về OFFLINE và dừng tracking.

### 3.3 Offer

- Offer tự hiện khi tài xế online (banner + màn chuyến mới có đếm ngược); địa chỉ
  đón/trả được reverse geocode, chưa có thì hiện "Đang cập nhật địa chỉ".
- Khi app ở nền, thông báo "Chuyến mới" độ ưu tiên cao mở đúng màn nhận chuyến.
- Đếm ngược chỉ để hiển thị; server quyết hạn offer (mặc định 30 s, cấu hình
  1–300 s). Nhận: `POST /driver/trips/{id}/accept`; từ chối:
  `POST /rides/{id}/reject`; offer bỏ quên được sweeper của Trip thu hồi.
- Nếu tài xế đang giữ chuyến (RESERVED/ON_TRIP), Trang chủ tự mở màn chuyến.

### 3.4 Đón khách, bắt đầu, hoàn thành

- `POST /driver/rides/{id}/arrived` ghi `DRIVER_ARRIVED`.
- Tài xế nhập PIN Rider đọc (`POST /driver/rides/{id}/pickup/verify`); sai được
  báo số lần còn lại, sai 5 lần trong 15 phút bị khoá 15 phút.
- `start` cần trạng thái `READY_TO_START` (hoặc `DRIVER_ARRIVED` đã authorize
  thanh toán), đúng assignment và PIN đã xác minh.
- Chỉ đường: trước khi đón là vị trí tài xế → điểm đón, sau khi bắt đầu là vị trí
  tài xế → điểm trả; tự tính lại sau mỗi ~300 m; giọng nói tiếng Việt đọc hướng
  dẫn rẽ ("Sau 180 m, rẽ phải"), có nút tắt tiếng; banner ETA "Còn 2,3 km · 7 phút".
- `complete` ghi `COMPLETED`, cập nhật membership của Rider trong cùng
  transaction; chuyến vẫn hoàn thành kể cả khi capture thanh toán sau đó lỗi.

### 3.5 Xác nhận thu tiền mặt

Chuyến CASH đã hoàn thành có nút **Đã thu tiền mặt** gọi
`POST /rides/{id}/cash-collected`. Chỉ tài xế được phân công gọi được; lệnh
idempotent (gọi lại trả mốc ghi nhận đầu tiên). Hoá đơn Rider, thu nhập và
membership cùng đọc một nguồn dữ liệu này. Chuyến đã trả online thì không còn nút
này và lệnh trả `409`.

### 3.6 Không đón được khách (Ride Rescue)

Trước khi bắt đầu chuyến, tài xế có thể báo "Không thể đón khách"
(`POST /rides/{id}/unable-to-pickup`). Chi tiết ở mục 5.2.

### 3.7 Thu nhập, lịch sử, tài khoản

- Tab Thu nhập: tổng hôm nay/theo ngày từ `GET /driver/earnings/summary|daily`,
  hiển thị net sau hoa hồng và thuế; điểm đánh giá từ `GET /driver/rating-summary`
  ("Chưa có đánh giá" khi chưa có).
- Tab Chuyến: chuyến đang giữ, tổng hợp theo ngày và lịch sử từng chuyến
  (`GET /driver/earnings/trips`) với gross → hoa hồng → thuế → net và trạng thái
  thu tiền/tip. Thu nhập là số liệu dự kiến từ cước đã khoá, không phải payout.
- Tab Tài khoản: hồ sơ, trạng thái điều phối, màn "Về TỚI" và logout. Logout dừng
  tracking, thu hồi phiên, không thay đổi trạng thái chuyến.

## 4. Giá, ưu đãi và membership

### 4.1 Bảng giá `p1-v1` (VND)

| Hạng | Mở cửa | Km đã gồm | Mỗi km | Mỗi phút | Phí đặt | Tối thiểu |
|---|---:|---:|---:|---:|---:|---:|
| `MOTORBIKE` | 12.000 | 1 | 10.000 | 300 | 2.000 | 20.000 |
| `CAR` | 25.000 | 1 | 15.000 | 500 | 5.000 | 55.000 |
| `LARGE_CAR` | 35.000 | 1 | 20.000 | 700 | 5.000 | 85.000 |

`GET /pricing/tiers` trả giá "từ …" cho Trang chủ, không khoá giá.

### 4.2 Thứ tự tính

```text
cơ bản + km + phút + phí đặt
  → surge (17:00–19:59 giờ Hà Nội, +20%, trần +50%)
  → promo (một mã mỗi chuyến)
  → giảm giá thành viên (trần 50.000đ/chuyến)
  → giá tối thiểu của hạng
  → VAT 8% (đã gồm trong giá)
  → hoa hồng 20% trên phần chưa thuế → driver net
```

Làm tròn half-away-from-zero về đồng nguyên ở từng thành phần; breakdown luôn cộng
khớp tổng. Tip cộng sau thuế/hoa hồng.

### 4.3 Route và quote lock

- Valhalla costing `motorcycle` cho xe máy, `auto` cho ô tô; timeout 2 s; cache 5 phút.
- Route hash (toạ độ làm tròn, hạng xe, bucket 100 m) chấp nhận sai lệch nhỏ nhưng
  từ chối tuyến khác hẳn.
- Production fail closed `503 ROUTE_UNAVAILABLE` khi Valhalla lỗi; chỉ Development
  dùng khoảng cách đường chim bay.
- Quote lưu snapshot 5 phút; `POST /rides` với `quoteId` không tính lại giá. Mọi
  sai khác trả `QUOTE_INVALID` hoặc `QUOTE_EXPIRED` trước khi ghi.

### 4.4 Mã ưu đãi

| Mã | Giảm | Điều kiện |
|---|---|---|
| `TOI20` | 20%, tối đa 30.000đ | Cước từ 50.000đ |
| `XEMAY15` | 15.000đ | Cước từ 30.000đ |

Promo là cấu hình `Pricing:Promos` của Trip; mã không phân biệt hoa thường và
được đóng băng trong snapshot giá.

### 4.5 Membership

| Hạng | Chuyến hoàn thành (30 ngày) | hoặc chi tiêu (30 ngày) | Giảm |
|---|---:|---:|---:|
| BRONZE | — | — | 0% |
| SILVER | 5 | 1.000.000đ | 3% |
| GOLD | 20 | 5.000.000đ | 5% |
| PLATINUM | 50 | 15.000.000đ | 8% |

- Chỉ tính chuyến `COMPLETED` đã thanh toán: chuyến CASH có xác nhận thu tiền của
  tài xế, phương thức khác đã được Payment authorize. Chi tiêu là cước sau giảm
  giá, không gồm tip.
- Mặc định đạt một trong hai ngưỡng (`RequireBothThresholds=false`).
- Override hạng cho tài khoản cụ thể qua cấu hình `Membership:Overrides`.

## 5. Matching và Ride Rescue

### 5.1 Matching theo stage

| Stage | Bán kính | Số ứng viên tối đa |
|---|---:|---:|
| S0 | 3 km | 5 |
| S1 | 10 km | 10 |
| S2 | 25 km | 20 |

- Ứng viên lấy từ Redis GEO: phải `AVAILABLE`, vị trí mới trong 60 s, đúng hạng
  xe. Xếp hạng tất định theo snapshot và cấu hình.
- Chỉ sang stage kế khi mọi attempt hiện tại đã có kết luận; hết S2 thì chuyến
  `MATCH_FAILED`. Reservation thật do Driver service quyết trên PostgreSQL.
- Bán kính stage là cấu hình `Matching:Progressive`; mặc định được nới rộng để hai
  thiết bị ở hai quận khác nhau vẫn ghép được.
- `GET /nearby-drivers` (Rider) trả ô lưới 250 m ẩn danh (ẩn ô dưới 3 tài xế);
  chỉ mang tính tham khảo, Trang chủ không vẽ marker xe.

### 5.2 Ride Rescue

1. Tài xế báo không đón được khách kèm assignment hiện tại.
2. Trip chuyển `RECOVERING`, thu hồi PIN cũ, nhả đúng reservation cũ.
3. Khi việc nhả đã có kết luận: `matchingRound += 1`, chuyến về `MATCHING`, giữ
   nguyên `tripId` và giá đã khoá.
4. Tài xế mới nhận chuyến → PIN mới; tài xế cũ thấy chuyến đã được điều phối lại
   và mất quyền thao tác.
5. Không có tài xế thay thế → `CANCELLED (RESCUE_NO_DRIVER)`.

Tối đa một lần rescue mỗi chuyến. Rescue cần bật `ReplacementTransport` ở Trip và
`Matching:ReplacementAuthority` ở Matching (stack integration bật sẵn); khi tắt,
endpoint `unable-to-pickup` không được map.

## 6. Thanh toán

- **Tiền mặt:** mặc định. Payment service là bộ mô phỏng authorize/capture/void
  được Trip saga điều khiển qua RabbitMQ; số tiền thực thu được ghi bằng xác nhận
  của tài xế (mục 3.5).
- **Thanh toán online (sandbox nội bộ):** nằm trong Trip service, mặc định tắt
  (`Payment:Sandbox:Enabled`, bật sẵn trong `compose.integration.yaml`).
  1. Rider bấm **Thanh toán online (Sandbox)** trên chuyến đang đi hoặc đã xong.
  2. App gọi `POST /rides/{id}/sandbox-payment`, nhận `checkoutUrl` và mở trình duyệt.
  3. Trang checkout ghi rõ "Sandbox nội bộ, không phải giao dịch thật", có
     **Thanh toán thử** / **Huỷ**.
  4. Form gửi `POST /sandbox/ipn` ký HMAC-SHA256; Trip kiểm chữ ký, đánh dấu đã
     trả (idempotent, giữ mốc đầu tiên).
  5. App poll `GET /rides/{id}/sandbox-payment` mỗi 2 s; hoá đơn chuyển "Đã thanh
     toán online"; trang thành công có link `toi://payment/return?tripId=…`.
- Một chuyến không thể vừa ghi thu tiền mặt vừa trả online: phiên online chỉ mở
  khi chuyến đang diễn ra hoặc đã hoàn thành và chưa có ghi nhận thanh toán nào.

## 7. Realtime và thông báo

- **SSE:** Rider và Driver nhận snapshot khi trạng thái chuyến đổi, heartbeat mỗi
  15 s; reconnect có backoff và luôn có polling song song.
- **Polling:** chuyến đang diễn ra 5 s (15 s khi SSE khoẻ), chat 2 s, badge chưa
  đọc 5 s. Mọi action xong đều refetch trạng thái chuẩn.
- **Chat:** mở từ `DRIVER_RESERVED` tới `IN_PROGRESS`; tối đa 500 ký tự, 20 tin/phút;
  có read receipt và số tin chưa đọc; chuyến kết thúc trả `409 CHAT_CLOSED`.
- **FCM:** backend gửi tin dạng data khi chuyến/thanh toán thay đổi; app hiển thị
  nội dung chung "Bạn có cập nhật chuyến đi." / "Bạn có cập nhật thanh toán.",
  không hiển thị mã định danh hay kết quả thanh toán.
- **Offer nền:** xem mục 3.3.

## 8. Ngoài phạm vi

Không có trong sản phẩm: thanh toán thẻ/ví thật, hoàn tiền, payout và đối soát,
KYC/hồ sơ giấy tờ tài xế, gọi điện che số (chỉ có hotline), SOS/chia sẻ hành
trình, trung tâm thông báo, phí huỷ/phí chờ, giao diện quản trị và MFA trên app.
