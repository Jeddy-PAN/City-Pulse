package hk.citypulse.catalog.internal;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param root          注册表 YAML 所在目录（仓库根目录的 datasets/）
 * @param contractsRoot JSON Schema 所在目录（仓库根目录的 contracts/catalog/）
 * @param gitCommit     当前配置对应的 commit，从环境变量 GIT_COMMIT 读取，可以为空
 */
@ConfigurationProperties("citypulse.catalog")
public record CatalogProperties(String root, String contractsRoot, String gitCommit) {

    public CatalogProperties {
        root = isBlank(root) ? "../datasets" : root;
        contractsRoot = isBlank(contractsRoot) ? "../contracts/catalog" : contractsRoot;
        gitCommit = isBlank(gitCommit) ? null : gitCommit;
    }

    Path rootPath() {
        return Path.of(root);
    }

    Path contractsRootPath() {
        return Path.of(contractsRoot);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
