package hk.citypulse;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/** 模块边界检查（D00 §6.1）。不需要 Docker。 */
class ModularityTests {

    static final ApplicationModules MODULES = ApplicationModules.of(CityPulseApplication.class);

    @Test
    void verifiesModuleBoundaries() {
        MODULES.verify();
    }

    @Test
    void writesModuleDocumentation() {
        // 输出到 target/spring-modulith-docs/（PlantUML 模块图等）
        new Documenter(MODULES).writeDocumentation();
    }
}
