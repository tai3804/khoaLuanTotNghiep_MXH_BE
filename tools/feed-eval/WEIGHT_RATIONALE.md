# Trọng số bảng tin: chọn từ đâu, vì sao, và bằng chứng

Mọi số liệu "bằng chứng" lấy từ `report/feed_weight_report.md` (dữ liệu demo ngày 22/12/2026: 325 bài, 2324 tương tác, 40 người xem, 178 ca).
Công thức: `Score = (Affinity + 0.6·Engagement + 0.4) · (0.2 + 0.8·Freshness) · Quality`.

## Nguồn gốc thật của các con số

* Trong mã và tài liệu kỹ thuật **không có ghi chép nào về một thí nghiệm hay hiệu chỉnh** đã dẫn tới các con số này; lịch sử git chỉ có các commit tính năng.
  Tài liệu `EMBEDDING_AND_RECOMMENDATION_ALGORITHMS.md` (mục 10) còn ghi thẳng các trọng số của phần tìm kiếm là "đặt tay". Trung thực nhất là coi các
  trọng số bảng tin cũng là **đặt tay theo phán đoán kỹ thuật**, giữ thứ tự ưu tiên hợp lý (bạn bè > đang theo dõi > nhóm) và cùng thang với các phần khác.
  (Nếu nhóm còn nhớ một lý do khác lúc đặt, hãy bổ sung vào cột "Lý do thiết kế"; tôi không có nguồn nào để khẳng định thêm.)
* Cấu trúc (độ thân thiết × mức tương tác × suy giảm theo thời gian) là ý tưởng quen thuộc của bảng tin mạng xã hội (kiểu EdgeRank); chỉ **cấu trúc** có tiền lệ,
  các hệ số cụ thể thì không lấy từ bài báo nào.
* Có nguồn gốc thật: MMR (Carbonell & Goldstein, SIGIR 1998) cho phần đa dạng hoá, `λ` là tham số đánh đổi do bài báo định nghĩa, còn **0.7 là lựa chọn của nhóm**.
  Chế độ "Nổi bật" mượn dạng `điểm/(tuổi+2)^g` của Hacker News; số mũ `g = 1.3` là của nhóm (con số thường được trích dẫn cho Hacker News là 1.8; tôi chưa đối chiếu lại nguồn trực tiếp). Chế độ này không nằm trong thí nghiệm.

## Từng trọng số: lý do thiết kế và bằng chứng từ thí nghiệm

| Tham số (mặc định) | Lý do thiết kế | Bằng chứng (NDCG@10; Δ so với hiện tại, `*` = có ý nghĩa) | Kết luận |
|:---|:---|:---|:---|
| Nửa đời độ mới **24 giờ** | Bài cũ mất giá theo hàm mũ; bảng tin cần "mới" | ×0.5: −0.055 `*`; ×0.75: −0.020 `*`; ×1.25: +0.001; ×1.5: −0.000; ×2: −0.030 `*`. Bỏ suy giảm hẳn: −0.297 `*` | **Được ủng hộ mạnh nhất.** Cực đại nằm ở khoảng 24 đến 36 giờ, 24 giờ nằm trong vùng phẳng đó |
| Sàn độ mới **0.2** | Bài cũ vẫn còn chút điểm để bài hay không biến mất | ×0.75 (0.15): +0.015 `*`; ×1.25 trở lên: −0.023 đến −0.075 `*` | Gợi ý nhẹ rằng sàn thấp hơn (≈ 0.15) tốt hơn; chưa hiệu chỉnh đa so sánh nên chỉ là gợi ý |
| Điểm lọc cộng tác (CF) **2.5** | Người có thói quen giống mình cũng thích bài này | Bỏ CF: −0.022 (n.s.); bỏ CF **và** hồ sơ sở thích: −0.046 `*`; ×0.75: −0.009 `*`; các mức khác n.s. | Cả nhóm tín hiệu AI **có ích có ý nghĩa**; riêng 2.5 là một điểm trong vùng phẳng |
| Điểm hồ sơ sở thích **2.0** | Bài giống những gì mình từng quan tâm | Bỏ: −0.030 `*`; ×0.5: −0.018 `*`; ×0.75: −0.009 `*`; ×1.25/×1.5: +0.006/+0.009 (n.s.) | Có ích. Dữ liệu nghiêng nhẹ về mức cao hơn nhưng chưa đủ để kết luận (kiểm định chéo không xác nhận) |
| Hệ số lịch sử tương tác **1.2** (trần 3) | Hay tương tác với ai thì thấy nhiều bài người đó | ×1.25: −0.013 `*`; ×1.5: −0.022 `*`; ×0.75: +0.004 (n.s.). Trần 3: không có tác dụng (hiếm khi chạm trần) | Không thể nói 1.2 tối ưu: nhỏ hơn cũng được, lớn hơn thì tệ hơn |
| Bạn bè **3.0** | Người thân nhất được ưu tiên nhất | Chỉ 2.5% bài ứng viên là của bạn bè; bỏ: −0.005 (n.s.); đổi ×0.5…×2: độ lệch tối đa 0.003 | **Không đo được** với dữ liệu này: tín hiệu quá hiếm |
| Đang theo dõi **2.0** | Quan tâm nhưng chưa thân bằng bạn bè | Δ = 0.0000 ở mọi mức. Lý do: 583/589 lượt theo dõi của người xem cũng là bạn bè (kết bạn tạo cả theo dõi), nên 0% bài ứng viên là "chỉ theo dõi" | **Không đo được**; không phải lỗi mã |
| Nhóm đã tham gia **1.5** | Bài trong nhóm mình tham gia có liên quan | Bỏ: −0.011 (n.s.); ×0.5: +0.002 (n.s.); ×1.5: −0.015 `*` | Không có bằng chứng 1.5 cần thiết; tăng thêm thì tệ hơn |
| Hệ số mức tương tác **0.6** và hằng **0.4** | `ln(1+…)` làm tương tác tăng giảm dần; hằng tránh điểm 0 | Bỏ mức tương tác: −0.022 (n.s.); đổi ×0.5…×2: đều n.s. | Không phân biệt được các giá trị lân cận |
| Thưởng media **0.15**, bài dài **0.10** | Bài có ảnh / dài thường chất lượng hơn | Media ×1.25 trở lên: −0.007 đến −0.015 `*`; bỏ cả hai thưởng: +0.010 (n.s.); bài dài: độ lệch tối đa 0.001 | Dữ liệu **không ủng hộ** thưởng này (62% bài ứng viên đã có media nên ít phân biệt) |
| MMR `λ` **0.7** | Cân bằng độ liên quan và đa dạng | λ 1.0 → 0.7 → 0.4: NDCG@10 0.472 → 0.460 → 0.444; số tác giả khác nhau trong top 10: 8.3 → 9.4 → 10.0; ILD 0.399 → 0.413 → 0.431 | Là **đánh đổi sản phẩm**, không có "tối ưu" duy nhất; 0.7 mất ≈ 0.012 NDCG để đổi lấy đa dạng hơn |

## Kết quả tổng

| So sánh (NDCG@10) | Kết quả |
|:---|:---|
| Hiện tại so với **ngẫu nhiên** | 0.460 so với 0.122; +0.338 `*` |
| Hiện tại so với **nhiều tương tác nhất** | 0.460 so với 0.192; +0.268 `*` |
| Hiện tại so với **mới nhất trước** | 0.460 so với 0.429; +0.031, khoảng [−0.028; +0.092]: **chưa chứng minh được là tốt hơn** |
| Hiện tại so với chế độ **Nổi bật** | 0.460 so với 0.446; +0.015, khoảng [−0.021; +0.052]: chưa chứng minh |
| Bỏ CF và hồ sơ sở thích | 0.414, thấp hơn cả "mới nhất trước" (0.429): giá trị của công thức đến từ tín hiệu AI, không phải từ các trọng số xã hội |
| Bộ tìm kiếm trọng số, chấm trên người dùng chưa thấy | +0.001, khoảng [−0.018; +0.018]: **không tìm được bộ nào tốt hơn có ý nghĩa** |

## Điều có thể và không thể nói với hội đồng

Có thể nói (có số liệu):
1. Công thức đã được phát lại trên lịch sử thật và vượt rõ ràng xếp hạng ngẫu nhiên và xếp theo độ phổ biến.
2. Hai thành phần quan trọng nhất đã được kiểm chứng: độ mới (nửa đời 24 giờ nằm trong vùng tối ưu) và nhóm tín hiệu AI (CF + hồ sơ sở thích, bỏ đi thì tệ hơn có ý nghĩa).
3. Một bộ tìm kiếm trọng số tự động không tìm được cấu hình tốt hơn một cách có ý nghĩa trên người dùng chưa thấy, tức là không có bằng chứng rằng trọng số hiện tại sai.

Không nên nói:
1. "Trọng số tối ưu". Dữ liệu chỉ cho thấy nhiều trọng số nằm trong vùng phẳng; các con số cụ thể (3.0, 2.0, 1.5, 0.6, 0.4…) là đặt tay và không phân biệt được với lân cận của chúng.
2. "Tốt hơn xếp theo thời gian". Điểm trung bình cao hơn nhưng khoảng tin cậy chứa 0.
3. Bất cứ điều gì về trọng số bạn bè / đang theo dõi: dữ liệu demo gần như không có tình huống để đo.

Việc cần làm nếu muốn kết luận chắc hơn: thêm người dùng và dữ liệu thật hơn, hoặc chạy A/B trực tiếp (chia người dùng thành hai nhóm dùng hai bộ trọng số); chạy lại `FeedWeightExperimentTest` là đủ để cập nhật mọi số ở trên.
