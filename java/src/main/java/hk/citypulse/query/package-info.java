/**
 * 查询层：对外只读 REST API（D08、P02 §3）。
 */
@ApplicationModule(displayName = "Query", allowedDependencies = {"shared", "core :: api"})
package hk.citypulse.query;

import org.springframework.modulith.ApplicationModule;
