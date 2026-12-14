package hk.citypulse.catalog.internal;

import java.util.List;

/** 注册表配置不合法。一次列出所有问题，方便一次改完（D01 §6.2）。 */
public class CatalogConfigException extends RuntimeException {

    private final List<String> problems;

    public CatalogConfigException(List<String> problems) {
        super(format(problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }

    private static String format(List<String> problems) {
        var sb = new StringBuilder("注册表配置不合法（共 ").append(problems.size()).append(" 处）：");
        problems.forEach(p -> sb.append(System.lineSeparator()).append("  - ").append(p));
        return sb.toString();
    }
}
