package hk.citypulse.rawstore.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 原始层对外接口（D03 §9）。
 * <p>
 * V1 与 D03 §9 的差别：内容用 {@code byte[]}（单个文件 KB～MB 级）；{@code recordSighting} 带 mode；
 * 存档包走本地文件路径，不把整包读进内存（P01 §4.4）。
 */
public interface RawStore {

    /** live / refetch 落地：按时间线规则判断新版本、看到、拆分、向前延伸或同刻冲突（D03 §4.2）。 */
    LandingResult land(LandingRequest request);

    /** 304：确认最新版本在 {@code seenAt} 仍然有效（D03 §4.7）。 */
    void recordSighting(VersionKey key, Instant seenAt, RawMode mode);

    /** 采集时内容校验不过（CONTENT_MISMATCH）：正文进隔离区，不进时间线（D03 §11）。 */
    QuarantineResult quarantine(QuarantineRequest request);

    /**
     * 存档包落地（D03 §6.1）：整包保存，成员按 {@code (archived_at, member_path)} 排序后逐个按时间线规则落地，
     * 分批提交，可断点续跑。同一个包（相同 sha256）已完成时直接返回。
     */
    BundleLandingResult landBundle(BundleLandingRequest request, ContentInspector inspector);

    /** 资源下是否已有某个时间戳的包且已完成（补数时跳过用）。 */
    boolean hasCompleteBundle(String resourceId, String period, String bundleTimestamp);

    /** 按 {@code (archived_at, member_path)} 顺序读一个包产生的新版本（只打开一次包）。 */
    void forEachNewMember(UUID bundleId, Consumer<RawContent> consumer);

    /** 读取一个版本的原始字节（已解压），并校验 sha256。包内成员同样支持。 */
    RawContent open(UUID fileId);

    /** 有效区间与 [from, to) 有交集的版本，按时间排序（不含 redundant / conflict）。 */
    List<RawFileView> versions(VersionKey key, Instant from, Instant to);
}
