/**
 * 处理层：解码原始文件、按目录映射配置标准化并写入 Core（D04、P02 §2）。
 */
@ApplicationModule(displayName = "Process", allowedDependencies = {"shared", "catalog :: api", "rawstore :: api", "core :: api"})
package hk.citypulse.process;

import org.springframework.modulith.ApplicationModule;
