# Bộ kiểm thử trọng số bảng tin

Trả lời câu hỏi "trọng số của thuật toán đề xuất bài viết có đáng tin không" bằng số liệu, không bằng lời. Công thức đang chạy thật là
`PostRelevanceScorer` (xem mục 4.1 của `EMBEDDING_AND_RECOMMENDATION_ALGORITHMS.md`); bộ này chấm lại **đúng mã đó** với các bộ trọng số khác.

## Cách làm (phát lại lịch sử)

1. `export_dataset.py` đọc (chỉ SELECT) bài viết, thích / bình luận / chia sẻ, bạn bè, theo dõi, thành viên nhóm và vector nhúng từ CSDL.
   Không xuất nội dung bài viết. Tệp kết quả có ID người dùng nên **không commit** (đã nằm trong `.gitignore`).
2. `FeedReplay` cứ 3 ngày đặt một thời điểm T. Với mỗi người sẽ tương tác trong 7 ngày tới, nó dựng lại bảng tin **tại T**:
   ứng viên (cửa sổ 14 → 60 → 365 ngày, ≤ 400 bài, như `FeedRankingService.selectCandidates`), bạn bè / nhóm / số thích tại T,
   điểm lọc cộng tác và hồ sơ sở thích tính bằng chính `ItemCollaborativeFilter` / `UserInterestProfile`.
   Đáp án = những bài người đó thật sự thích (1) / bình luận (2) / chia sẻ (3) **sau** T. Không có dữ liệu tương lai lọt vào đặc trưng
   (có test: `FeedExperimentTest.replayDoesNotLeakTheFutureIntoFeaturesOrAnswers`).
3. `FeedWeights` gom 15 tham số của công thức; `FeedWeights.DEFAULT` đúng bằng giá trị đang chạy (có test so điểm với mã gốc).
4. `FeedWeightExperiment` chạy: so với các cách xếp hạng đơn giản, tắt từng thành phần, đổi từng trọng số ×0.5…×2, đường cong MMR (độ chính xác so với độ đa dạng),
   và bộ tìm kiếm trọng số (coordinate ascent) chấm trên **người dùng chưa từng dùng để học** (5-fold theo người dùng).
   Mọi hiệu số có khoảng tin cậy 95% bootstrap theo người dùng; `*` = khoảng không chứa 0.

## Chạy

```bash
# 1. xuất dữ liệu (cần .env ở thư mục gốc BE và psql)
PSQL=/đường/dẫn/psql python tools/feed-eval/export_dataset.py

# 2. chạy thí nghiệm (~1 phút), báo cáo ghi ra tools/feed-eval/report/feed_weight_report.md
cd post-service
./mvnw test -Dtest=FeedWeightExperimentTest \
  -DfeedEval.data=../tools/feed-eval/feed_eval_data.json \
  -DfeedEval.report=../tools/feed-eval/report/feed_weight_report.md
```

Không có `-DfeedEval.data` thì test này bị bỏ qua, `mvn test` thường không bị ảnh hưởng. Kết quả tất định (hạt giống cố định).

## Đọc kết quả thế nào, và giới hạn

* Đáp án là hành vi đã ghi lại, mà bảng tin cũ quyết định người dùng nhìn thấy gì (**exposure bias**); chưa có thử nghiệm A/B trực tiếp.
* Dữ liệu cỡ demo (xem số người và số ca ở đầu báo cáo), nên khoảng tin cậy rộng. "Không phân biệt được" khác với "bằng nhau".
* Không đo được: boost theo chủ đề vừa tìm, điểm bài của chính mình, điểm uy tín tác giả, chế độ "Nổi bật", nửa đời CF 14 ngày và hệ số co CF.
* Có hơn 60 phép so sánh trong báo cáo, không hiệu chỉnh đa so sánh; một vài `*` lẻ có thể là ngẫu nhiên.

Giải thích từng trọng số: xem `WEIGHT_RATIONALE.md`. Báo cáo gần nhất: `report/feed_weight_report.md`.

## Trang demo cho hội đồng (`demo/feed_weight_demo.html`)

Một tệp HTML mở thẳng bằng trình duyệt, không cần server, CSDL hay mạng. Bốn tab: (1) kéo thanh trượt chỉnh trọng số và xem top 10 của một người đổi theo, so với cấu hình hiện tại;
(2) nút "Chạy kiểm tra" chấm lại toàn bộ ca, so với xếp ngẫu nhiên / mới nhất / phổ biến / nổi bật, tắt từng thành phần và vẽ đường cong độ nhạy; (3) báo cáo thí nghiệm; (4) nguồn gốc từng trọng số.
Dữ liệu trong trang đã ẩn danh (chỉ số thứ tự, không UUID, không nội dung bài viết).

```bash
cd post-service
./mvnw test -Dtest=FeedWeightExperimentTest#exportDemoData \
  -DfeedEval.data=../tools/feed-eval/feed_eval_data.json -DfeedEval.demoOut=../tools/feed-eval/demo/build
cd ../tools/feed-eval/demo
node verify_demo.js build/demo_data.json build/verify.json   # bản JS chấm y hệt mã Java (đối chiếu từng ca)
python build_demo.py                                          # ra feed_weight_demo.html
```
