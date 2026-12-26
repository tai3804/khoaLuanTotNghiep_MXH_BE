package iuh.fit.postservice.application.service.ranking;

/**
 * Bộ tham số của công thức chấm điểm bảng tin (chế độ RELEVANCE). Mặc định {@link #DEFAULT} đúng bằng các hằng số đang chạy
 * thật, nên {@link PostRelevanceScorer#score(PostRelevanceScorer.Mode, PostRelevanceScorer.Signals)} cho kết quả y hệt trước đây.
 * Lớp này chỉ để bộ thí nghiệm offline (xem {@code tools/feed-eval}) thử các giá trị khác mà không sửa mã đang chạy.
 *
 * <p>Không gồm: điểm bài của chính mình, boost theo chủ đề vừa tìm và chế độ TRENDING (không có dữ liệu lịch sử để đo).
 */
public record FeedWeights(
        double friend,
        double following,
        double memberGroup,
        double interactionCap,
        double interactionCoef,
        double cfWeight,
        double contentWeight,
        double engagementCoef,
        double baseConstant,
        double halfLifeHours,
        double freshnessFloor,
        double mediaBonus,
        double longTextBonus,
        double mmrLambda,
        double authorRepeatPenalty) {

    public static final FeedWeights DEFAULT = new FeedWeights(
            PostRelevanceScorer.FRIEND, PostRelevanceScorer.FOLLOWING, PostRelevanceScorer.MEMBER_GROUP,
            PostRelevanceScorer.INTERACTION_CAP, 1.2, PostRelevanceScorer.CF_WEIGHT, PostRelevanceScorer.CONTENT_WEIGHT,
            0.6, 0.4, PostRelevanceScorer.FRESHNESS_HALF_LIFE_HOURS, 0.2, 0.15, 0.10,
            MmrReranker.DEFAULT_LAMBDA, PostRelevanceScorer.AUTHOR_REPEAT_PENALTY);

    /** Tên tham số theo đúng thứ tự của record, dùng cho báo cáo. */
    public static final String[] NAMES = {
            "friend", "following", "memberGroup", "interactionCap", "interactionCoef", "cfWeight", "contentWeight",
            "engagementCoef", "baseConstant", "halfLifeHours", "freshnessFloor", "mediaBonus", "longTextBonus",
            "mmrLambda", "authorRepeatPenalty"};

    public double[] toArray() {
        return new double[]{friend, following, memberGroup, interactionCap, interactionCoef, cfWeight, contentWeight,
                engagementCoef, baseConstant, halfLifeHours, freshnessFloor, mediaBonus, longTextBonus, mmrLambda,
                authorRepeatPenalty};
    }

    public static FeedWeights fromArray(double[] a) {
        return new FeedWeights(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[8], a[9], a[10], a[11], a[12], a[13], a[14]);
    }

    /** Bản sao với tham số thứ {@code index} (theo {@link #NAMES}) đổi thành {@code value}. */
    public FeedWeights with(int index, double value) {
        double[] a = toArray();
        a[index] = value;
        return fromArray(a);
    }
}
