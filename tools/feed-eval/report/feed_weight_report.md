# Thí nghiệm trọng số bảng tin (offline replay)

Dữ liệu: 325 bài, 2324 tương tác (thích / bình luận / chia sẻ), 888 quan hệ, 175 thành viên nhóm. Tương tác thuộc về 40 người xem có ít nhất một ca.
Cách dựng ca: cứ 3 ngày đặt một thời điểm T; với mỗi người sẽ tương tác trong 7 ngày tới, dựng lại bảng tin tại T (ứng viên, bạn bè, nhóm, số thích tại T, CF, hồ sơ sở thích), đáp án = bài họ thật sự thích (1) / bình luận (2) / chia sẻ (3) sau T.
Số ca: **178** (người dùng "ấm" >= 5 tương tác trong 60 ngày: 167; "lạnh": 11). Trung bình 50 ứng viên và 2.6 bài đáp án mỗi ca.

> Dấu `*` = khoảng tin cậy 95% (bootstrap theo người dùng, 2000 lần) của hiệu so với cấu hình hiện tại KHÔNG chứa 0.
> **Giới hạn trung thực:** (a) đáp án là hành vi đã ghi lại, mà bảng tin cũ đã quyết định người dùng nhìn thấy gì (exposure bias); (b) dữ liệu cỡ demo, ít người dùng nên khoảng tin cậy rộng; (c) không đo được boost theo chủ đề vừa tìm, điểm bài của chính mình và điểm uy tín tác giả. Kết quả là bằng chứng so sánh tương đối giữa các cấu hình, không phải chứng minh tối ưu tuyệt đối.

## 0. Tín hiệu nào thật sự có mặt trong dữ liệu (tỉ lệ bài ứng viên)

Một trọng số chỉ đo được khi tín hiệu của nó xuất hiện đủ nhiều và đủ khác nhau giữa các bài. Bảng này giải thích vì sao có trọng số cho kết quả "không phân biệt được" ở các mục sau.

| Tín hiệu | Tỉ lệ ứng viên có tín hiệu |
|:---|--:|
| Tác giả là bạn bè | 2.5% |
| Tác giả chỉ được theo dõi (không phải bạn) | 0.0% |
| Bài trong nhóm mình tham gia | 38.6% |
| Đã tương tác với tác giả trong 30 ngày | 44.5% |
| Có điểm lọc cộng tác (CF > 0) | 81.8% |
| Có điểm hồ sơ sở thích (> 0) | 92.1% |
| Có ảnh / video | 62.1% |

## 1. Hệ thống hiện tại so với các cách xếp hạng đơn giản

### Tất cả các ca (178 ca)

| Cách xếp hạng | NDCG@10 [CI 95%] | Recall@10 | HitRate@10 | MRR | Hiện tại − cách này (NDCG@10) |
|:---|:---|--:|--:|--:|:---|
| Ngẫu nhiên (trung bình 20 lần) | 0.1218 [0.1129; 0.1308] | 0.2218 | 0.4267 | 0.1691 | +0.3382 [+0.2861; +0.3923] * |
| Mới nhất trước | 0.4290 [0.3875; 0.4702] | 0.7212 | 0.8820 | 0.4161 | +0.0311 [-0.0277; +0.0923] |
| Nhiều tương tác nhất | 0.1919 [0.1497; 0.2389] | 0.3149 | 0.5787 | 0.2467 | +0.2682 [+0.2062; +0.3320] * |
| Nổi bật (HN gravity) | 0.4455 [0.3983; 0.4984] | 0.6314 | 0.8427 | 0.5240 | +0.0145 [-0.0209; +0.0523] |
| **Hiện tại (đầy đủ)** | 0.4600 [0.4064; 0.5143] | 0.6651 | 0.8371 | 0.5153 | — |

### Người dùng ấm (167 ca)

| Cách xếp hạng | NDCG@10 [CI 95%] | Recall@10 | HitRate@10 | MRR | Hiện tại − cách này (NDCG@10) |
|:---|:---|--:|--:|--:|:---|
| Ngẫu nhiên (trung bình 20 lần) | 0.1219 [0.1127; 0.1314] | 0.2204 | 0.4308 | 0.1709 | +0.3485 [+0.2946; +0.4062] * |
| Mới nhất trước | 0.4305 [0.3882; 0.4734] | 0.7218 | 0.8862 | 0.4208 | +0.0398 [-0.0208; +0.1055] |
| Nhiều tương tác nhất | 0.1853 [0.1447; 0.2310] | 0.3152 | 0.5868 | 0.2394 | +0.2851 [+0.2164; +0.3497] * |
| Nổi bật (HN gravity) | 0.4510 [0.4033; 0.5039] | 0.6305 | 0.8443 | 0.5350 | +0.0193 [-0.0182; +0.0573] |
| **Hiện tại (đầy đủ)** | 0.4703 [0.4170; 0.5258] | 0.6759 | 0.8503 | 0.5287 | — |

### Người dùng lạnh (11 ca)

| Cách xếp hạng | NDCG@10 [CI 95%] | Recall@10 | HitRate@10 | MRR | Hiện tại − cách này (NDCG@10) |
|:---|:---|--:|--:|--:|:---|
| Ngẫu nhiên (trung bình 20 lần) | 0.1214 [0.0741; 0.1846] | 0.2432 | 0.3636 | 0.1415 | +0.1822 [-0.0154; +0.3201] |
| Mới nhất trước | 0.4059 [0.2085; 0.6740] | 0.7121 | 0.8182 | 0.3446 | -0.1023 [-0.4794; +0.1838] |
| Nhiều tương tác nhất | 0.2921 [0.0264; 0.5543] | 0.3106 | 0.4545 | 0.3565 | +0.0115 [-0.1680; +0.2295] |
| Nổi bật (HN gravity) | 0.3625 [0.1774; 0.5033] | 0.6439 | 0.8182 | 0.3564 | -0.0589 [-0.1595; +0.0631] |
| **Hiện tại (đầy đủ)** | 0.3036 [0.1402; 0.4248] | 0.5000 | 0.6364 | 0.3107 | — |

## 2. Tắt từng thành phần (ablation)

Câu hỏi: thành phần này có thật sự đóng góp không? Δ < 0 và có `*` nghĩa là bỏ nó làm kết quả TỆ đi (thành phần có ích); Δ > 0 có `*` nghĩa là bỏ nó làm kết quả TỐT hơn (thành phần có hại); không có `*` = không phân biệt được với nhiễu.

| Phiên bản | NDCG@10 [CI 95%] | Δ so với hiện tại (tất cả) | Δ (người dùng ấm) |
|:---|:---|:---|:---|
| **Hiện tại** | 0.4600 [0.4093; 0.5146] | — | — |
| Bỏ điểm bạn bè (3.0 → 0) | 0.4547 [0.4038; 0.5114] | -0.0053 [-0.0229; +0.0067] | -0.0057 [-0.0250; +0.0071] |
| Bỏ điểm đang theo dõi (2.0 → 0) | 0.4600 [0.4093; 0.5146] | +0.0000 [+0.0000; +0.0000] | +0.0000 [+0.0000; +0.0000] |
| Bỏ điểm nhóm đã tham gia (1.5 → 0) | 0.4492 [0.4008; 0.5022] | -0.0108 [-0.0283; +0.0078] | -0.0131 [-0.0312; +0.0054] |
| Bỏ lịch sử tương tác với tác giả | 0.4489 [0.4017; 0.4966] | -0.0111 [-0.0387; +0.0154] | -0.0120 [-0.0413; +0.0152] |
| Bỏ toàn bộ tín hiệu xã hội | 0.4505 [0.4056; 0.4936] | -0.0095 [-0.0391; +0.0218] | -0.0123 [-0.0456; +0.0207] |
| Bỏ lọc cộng tác CF (2.5 → 0) | 0.4385 [0.3974; 0.4851] | -0.0215 [-0.0453; +0.0020] | -0.0228 [-0.0486; +0.0029] |
| Bỏ hồ sơ sở thích (2.0 → 0) | 0.4298 [0.3776; 0.4908] | -0.0303 [-0.0534; -0.0079] * | -0.0290 [-0.0524; -0.0062] * |
| Bỏ cả CF và hồ sơ sở thích | 0.4137 [0.3715; 0.4644] | -0.0463 [-0.0669; -0.0259] * | -0.0460 [-0.0686; -0.0251] * |
| Bỏ mức tương tác (0.6 → 0) | 0.4379 [0.3972; 0.4844] | -0.0221 [-0.0491; +0.0019] | -0.0205 [-0.0465; +0.0045] |
| Bỏ suy giảm theo độ mới (sàn 1.0) | 0.1628 [0.1207; 0.2123] | -0.2973 [-0.3525; -0.2437] * | -0.3147 [-0.3704; -0.2647] * |
| Bỏ thưởng chất lượng (media, bài dài) | 0.4700 [0.4192; 0.5241] | +0.0100 [-0.0053; +0.0250] | +0.0108 [-0.0060; +0.0270] |
| Bỏ MMR (λ = 1) | 0.4720 [0.4264; 0.5202] | +0.0119 [-0.0011; +0.0247] | +0.0145 [+0.0010; +0.0272] * |

## 3. Độ nhạy: đổi từng trọng số một (các trọng số khác giữ nguyên)

Mỗi ô là Δ NDCG@10 so với cấu hình hiện tại (kèm khoảng tin cậy 95%). Nếu trọng số hiện tại "tối ưu" thì không có ô nào dương có `*`; các ô gần 0 nghĩa là kết quả không nhạy với trọng số đó (chọn giá trị nào cũng như nhau, nên khó biện hộ một con số cụ thể).

| Tham số (mặc định) | ×0.5 | ×0.75 | ×1.25 | ×1.5 | ×2 |
|:---|:---|:---|:---|:---|:---|
| friend (3) | -0.0028 [-0.0087; +0.0000] | +0.0000 [+0.0000; +0.0000] | -0.0007 [-0.0021; +0.0000] | -0.0007 [-0.0021; +0.0000] | -0.0007 [-0.0021; +0.0000] |
| following (2) | +0.0000 [+0.0000; +0.0000] | +0.0000 [+0.0000; +0.0000] | +0.0000 [+0.0000; +0.0000] | +0.0000 [+0.0000; +0.0000] | +0.0000 [+0.0000; +0.0000] |
| memberGroup (1.50) | +0.0018 [-0.0104; +0.0148] | -0.0032 [-0.0121; +0.0057] | -0.0058 [-0.0168; +0.0041] | -0.0148 [-0.0276; -0.0018] * | -0.0168 [-0.0363; +0.0021] |
| interactionCap (3) | -0.0021 [-0.0077; +0.0032] | -0.0001 [-0.0003; +0.0000] | +0.0000 [+0.0000; +0.0000] | +0.0000 [+0.0000; +0.0000] | +0.0000 [+0.0000; +0.0000] |
| interactionCoef (1.20) | -0.0041 [-0.0190; +0.0114] | +0.0036 [-0.0065; +0.0134] | -0.0125 [-0.0189; -0.0065] * | -0.0221 [-0.0320; -0.0125] * | -0.0262 [-0.0390; -0.0142] * |
| cfWeight (2.50) | +0.0001 [-0.0124; +0.0130] | -0.0087 [-0.0173; -0.0005] * | -0.0062 [-0.0153; +0.0024] | -0.0041 [-0.0166; +0.0084] | -0.0076 [-0.0235; +0.0082] |
| contentWeight (2) | -0.0184 [-0.0293; -0.0084] * | -0.0091 [-0.0186; -0.0001] * | +0.0063 [-0.0007; +0.0138] | +0.0089 [-0.0021; +0.0203] | -0.0014 [-0.0199; +0.0172] |
| engagementCoef (0.600) | -0.0097 [-0.0239; +0.0040] | -0.0050 [-0.0124; +0.0024] | +0.0020 [-0.0070; +0.0104] | +0.0026 [-0.0104; +0.0144] | -0.0026 [-0.0211; +0.0152] |
| baseConstant (0.400) | -0.0075 [-0.0169; +0.0010] | -0.0023 [-0.0076; +0.0028] | +0.0013 [-0.0043; +0.0067] | +0.0051 [-0.0024; +0.0137] | +0.0088 [-0.0019; +0.0190] |
| halfLifeHours (24) | -0.0553 [-0.0764; -0.0335] * | -0.0204 [-0.0336; -0.0057] * | +0.0014 [-0.0127; +0.0146] | -0.0004 [-0.0190; +0.0180] | -0.0301 [-0.0542; -0.0037] * |
| freshnessFloor (0.200) | +0.0109 [-0.0062; +0.0265] | +0.0146 [+0.0044; +0.0250] * | -0.0228 [-0.0321; -0.0142] * | -0.0348 [-0.0547; -0.0181] * | -0.0748 [-0.1081; -0.0463] * |
| mediaBonus (0.150) | +0.0041 [-0.0080; +0.0155] | -0.0010 [-0.0071; +0.0038] | -0.0072 [-0.0142; -0.0011] * | -0.0111 [-0.0205; -0.0022] * | -0.0146 [-0.0269; -0.0026] * |
| longTextBonus (0.100) | +0.0009 [-0.0001; +0.0025] | +0.0004 [-0.0001; +0.0011] | -0.0004 [-0.0020; +0.0009] | -0.0014 [-0.0060; +0.0020] | -0.0000 [-0.0053; +0.0046] |

**Kết quả:** các thay đổi một trọng số sau cho NDCG@10 cao hơn có ý nghĩa (chưa hiệu chỉnh cho việc thử nhiều lần):
- freshnessFloor = 0.150 (+0.0146 [+0.0044; +0.0250] *)

## 4. MMR: đánh đổi giữa độ chính xác và độ đa dạng

λ = 1 là không đa dạng hoá. Độ đa dạng (ILD@10) = 1 − cosine trung bình giữa mọi cặp bài trong top 10. Hai thước đo kéo ngược nhau nên λ không có "tối ưu" duy nhất, đây là một lựa chọn sản phẩm.

| λ | NDCG@10 | ILD@10 | Số tác giả khác nhau trong top 10 |
|--:|--:|--:|--:|
| 1 | 0.4720 | 0.3991 | 8.30 |
| 0.900 | 0.4723 | 0.4030 | 8.72 |
| 0.800 | 0.4620 | 0.4068 | 9.08 |
| 0.700 (hiện tại) | 0.4600 | 0.4130 | 9.39 |
| 0.600 | 0.4548 | 0.4185 | 9.65 |
| 0.500 | 0.4490 | 0.4255 | 9.89 |
| 0.400 | 0.4444 | 0.4314 | 9.98 |

## 5. Bộ tìm kiếm trọng số (coordinate ascent) và kiểm định chéo theo người dùng

Tìm 13 tham số chấm điểm bằng cách tối đa hoá NDCG@10 trên các ca huấn luyện (có điều chuẩn L2 = 0.01 kéo về mặc định), rồi chấm bộ tìm được trên những người dùng KHÔNG tham gia huấn luyện (5-fold theo người dùng).

| | NDCG@10 trên người dùng chưa thấy khi học [CI 95%] |
|:---|:---|
| Trọng số hiện tại | 0.4600 [0.4101; 0.5131] |
| Trọng số do bộ tìm kiếm học (mỗi fold một bộ) | 0.4611 [0.4154; 0.5085] |
| Hiệu (học − hiện tại) | +0.0011 [-0.0175; +0.0178] |

Bộ tìm được khi học trên TOÀN BỘ dữ liệu (chỉ để xem hướng thay đổi; điểm này là trong mẫu nên lạc quan, không dùng làm bằng chứng): Δ NDCG@10 trong mẫu = +0.0213 [+0.0040; +0.0360] *

| Tham số | Hiện tại | Bộ tìm được | Thay đổi |
|:---|--:|--:|--:|
| friend | 3 | 3 | +0% |
| following | 2 | 2 | +0% |
| memberGroup | 1.50 | 1.50 | +0% |
| interactionCap | 3 | 3 | +0% |
| interactionCoef | 1.20 | 0.756 | -37% |
| cfWeight | 2.50 | 2.50 | +0% |
| contentWeight | 2 | 3 | +50% |
| engagementCoef | 0.600 | 0.600 | +0% |
| baseConstant | 0.400 | 0.472 | +18% |
| halfLifeHours | 24 | 24 | +0% |
| freshnessFloor | 0.200 | 0.200 | +0% |
| mediaBonus | 0.150 | 0.0881 | -41% |
| longTextBonus | 0.100 | 0.100 | +0% |

**Kết luận kiểm định chéo:** Không phân biệt được bộ học được với trọng số hiện tại trên người dùng chưa thấy (khoảng tin cậy chứa 0): dữ liệu này không đủ để chứng minh trọng số hiện tại là sai, cũng không đủ để chứng minh nó tối ưu.

## 6. Độ vững: đổi cửa sổ "đáp án" (tương tác trong bao nhiêu ngày sau T)

| Cửa sổ | Số ca | Ngẫu nhiên | Mới nhất | Nhiều tương tác | Hiện tại | Hiện tại − tốt nhất trong ba cách đơn giản |
|--:|--:|--:|--:|--:|--:|:---|
| 3 ngày | 171 | 0.1197 | 0.4296 | 0.1794 | 0.4419 | +0.0123 [-0.0391; +0.0659] |
| 7 ngày | 178 | 0.1218 | 0.4290 | 0.1919 | 0.4600 | +0.0311 [-0.0293; +0.0917] |
| 14 ngày | 175 | 0.1243 | 0.4230 | 0.2042 | 0.4707 | +0.0476 [-0.0147; +0.1086] |

