package hk.citypulse.process.internal;

import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.core.api.CoreWriter;
import hk.citypulse.core.api.MetricInfo;
import hk.citypulse.process.api.FileProcessResult;
import hk.citypulse.process.api.ProcessFacade;
import hk.citypulse.process.api.ProcessStatus;
import hk.citypulse.process.api.ResourceProcessReport;
import hk.citypulse.process.internal.CsvMapper.MappingResult;
import hk.citypulse.rawstore.api.RawBundleLanded;
import hk.citypulse.rawstore.api.RawContent;
import hk.citypulse.rawstore.api.RawFileLanded;
import hk.citypulse.rawstore.api.RawFileView;
import hk.citypulse.rawstore.api.RawStore;
import hk.citypulse.rawstore.api.VersionKey;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 处理层核心服务：消费原始层事件与手工补跑，按目录映射配置解码 CSV 并幂等写入 Core。
 * <p>
 * 使用 {@code PROPAGATION_REQUIRES_NEW} 隔离单文件写入与状态记录：既避免 {@code RawStore.forEachNewMember}
 * 的只读事务阻断写入，也保证包内单文件失败时状态可独立落库而不影响同包其余文件。
 */
@Service
class ProcessService implements ProcessFacade {

    private static final Logger log = LoggerFactory.getLogger(ProcessService.class);
    private static final int MAX_ERROR_LENGTH = 1000;

    private final CatalogQuery catalog;
    private final MappingRegistry mappings;
    private final RawStore rawStore;
    private final CoreWriter coreWriter;
    private final ProcessRepository repo;
    private final ProcessProperties properties;
    private final TransactionTemplate txNew;

    ProcessService(CatalogQuery catalog, MappingRegistry mappings, RawStore rawStore,
                   CoreWriter coreWriter, ProcessRepository repo, ProcessProperties properties,
                   PlatformTransactionManager txManager) {
        this.catalog = catalog;
        this.mappings = mappings;
        this.rawStore = rawStore;
        this.coreWriter = coreWriter;
        this.repo = repo;
        this.properties = properties;
        DefaultTransactionDefinition def = new DefaultTransactionDefinition();
        def.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.txNew = new TransactionTemplate(txManager, def);
    }

    void onRawFileLanded(RawFileLanded event) {
        if (!properties.isEnabled()) {
            return;
        }
        ResourceConfig resource = catalog.resource(event.resourceId()).orElse(null);
        if (resource == null) {
            return;
        }
        MappingSpec spec = mappings.find(resource).orElse(null);
        if (spec == null) {
            return;
        }
        if (!event.variant().equals(resource.primaryVariant())) {
            recordSkipped(event.fileId(), event.resourceId(), event.variant(),
                    "non-primary variant: " + event.variant());
            return;
        }
        RawContent content = rawStore.open(event.fileId());
        processRawContent(content, resource, spec);
    }

    void onRawBundleLanded(RawBundleLanded event) {
        if (!properties.isEnabled()) {
            return;
        }
        ResourceConfig resource = catalog.resource(event.resourceId()).orElse(null);
        if (resource == null) {
            return;
        }
        MappingSpec spec = mappings.find(resource).orElse(null);
        if (spec == null) {
            return;
        }
        if (!event.variant().equals(resource.primaryVariant())) {
            log.debug("Skipped non-primary bundle {} of {} (variant={})",
                    event.bundleId(), event.resourceId(), event.variant());
            return;
        }
        rawStore.forEachNewMember(event.bundleId(), content -> processRawContent(content, resource, spec));
    }

    @Override
    public FileProcessResult processFile(UUID fileId) {
        RawContent content = rawStore.open(fileId);
        VersionKey key = content.file().key();
        ResourceConfig resource = requireResource(key.resourceId());
        MappingSpec spec = requireMapping(resource);
        if (!key.variant().equals(resource.primaryVariant())) {
            return recordSkipped(fileId, key.resourceId(), key.variant(),
                    "non-primary variant: " + key.variant());
        }
        return processRawContent(content, resource, spec);
    }

    @Override
    public ResourceProcessReport processResource(String resourceId, Instant from, Instant to, boolean force) {
        ResourceConfig resource = requireResource(resourceId);
        MappingSpec spec = requireMapping(resource);
        String primaryVariant = resource.primaryVariant();
        List<RawFileView> versions = rawStore.versions(new VersionKey(resourceId, primaryVariant, ""), from, to);
        Set<UUID> alreadySucceeded = force ? Set.of() : repo.findSucceededFileIds(resourceId);

        int succeeded = 0;
        int skipped = 0;
        int failed = 0;
        int totalRead = 0;
        int totalWritten = 0;

        for (RawFileView view : versions) {
            if (!force && alreadySucceeded.contains(view.fileId())) {
                skipped++;
                continue;
            }
            FileProcessResult r = processRawContent(rawStore.open(view.fileId()), resource, spec);
            totalRead += r.rowsRead();
            totalWritten += r.rowsWritten();
            switch (r.status()) {
                case SUCCEEDED -> succeeded++;
                case SKIPPED -> skipped++;
                case FAILED -> failed++;
            }
        }
        return new ResourceProcessReport(resourceId, versions.size(), succeeded, skipped, failed,
                totalRead, totalWritten);
    }

    private FileProcessResult processRawContent(RawContent content, ResourceConfig resource, MappingSpec spec) {
        UUID fileId = content.file().fileId();
        String resourceId = resource.id();
        String variant = content.file().key().variant();
        long startNs = System.nanoTime();
        try {
            MappingResult result = CsvMapper.map(resource.datasetId(), resourceId, resource.encoding(),
                    spec, fileId, content.bytes());
            Integer writtenObj = txNew.execute(status -> {
                for (MetricInfo metric : result.metrics()) {
                    coreWriter.ensureMetric(metric);
                }
                coreWriter.ensureEntities(result.entities());
                int written = coreWriter.upsertObservations(result.points());
                int durationMs = elapsedMs(startNs);
                repo.upsertStatus(fileId, resourceId, variant, ProcessStatus.SUCCEEDED,
                        result.rowsRead(), written, null, durationMs, Instant.now());
                return written;
            });
            int written = writtenObj == null ? 0 : writtenObj;
            int durationMs = elapsedMs(startNs);
            log.debug("Processed {} ({}) -> read={}, written={} in {} ms",
                    fileId, resourceId, result.rowsRead(), written, durationMs);
            return new FileProcessResult(fileId, resourceId, variant, ProcessStatus.SUCCEEDED,
                    result.rowsRead(), written, null, durationMs);
        } catch (RuntimeException e) {
            int durationMs = elapsedMs(startNs);
            String msg = truncate(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            log.warn("Failed to process file {} ({}): {}", fileId, resourceId, msg, e);
            txNew.executeWithoutResult(status -> repo.upsertStatus(
                    fileId, resourceId, variant, ProcessStatus.FAILED, 0, 0, msg, durationMs, Instant.now()));
            return new FileProcessResult(fileId, resourceId, variant, ProcessStatus.FAILED,
                    0, 0, msg, durationMs);
        }
    }

    private FileProcessResult recordSkipped(UUID fileId, String resourceId, String variant, String reason) {
        txNew.executeWithoutResult(status -> repo.upsertStatus(
                fileId, resourceId, variant, ProcessStatus.SKIPPED, 0, 0, reason, 0, Instant.now()));
        return new FileProcessResult(fileId, resourceId, variant, ProcessStatus.SKIPPED, 0, 0, reason, 0);
    }

    private ResourceConfig requireResource(String resourceId) {
        return catalog.resource(resourceId)
                .orElseThrow(() -> new IllegalArgumentException("未知资源: " + resourceId));
    }

    private MappingSpec requireMapping(ResourceConfig resource) {
        return mappings.find(resource)
                .orElseThrow(() -> new IllegalArgumentException("资源未配置映射文件: " + resource.id()));
    }

    private static int elapsedMs(long startNs) {
        return (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - startNs) / 1_000_000L);
    }

    private static String truncate(String s) {
        return s.length() <= MAX_ERROR_LENGTH ? s : s.substring(0, MAX_ERROR_LENGTH);
    }
}
