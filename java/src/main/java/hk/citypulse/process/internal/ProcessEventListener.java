package hk.citypulse.process.internal;

import hk.citypulse.rawstore.api.RawBundleLanded;
import hk.citypulse.rawstore.api.RawFileLanded;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** 监听原始层事件并驱动处理层解码入库（P02 §2.5）。 */
@Component
class ProcessEventListener {

    private final ProcessService service;

    ProcessEventListener(ProcessService service) {
        this.service = service;
    }

    @ApplicationModuleListener
    void on(RawFileLanded event) {
        service.onRawFileLanded(event);
    }

    @ApplicationModuleListener
    void on(RawBundleLanded event) {
        service.onRawBundleLanded(event);
    }
}
