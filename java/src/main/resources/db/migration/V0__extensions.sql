-- 数据库扩展与各模块的 schema（D00 §5.4、D09 §3.2）
-- 表结构随各模块在后续迁移脚本中加入：V1__catalog、V2__raw、V3__ops

CREATE EXTENSION IF NOT EXISTS timescaledb;
CREATE EXTENSION IF NOT EXISTS postgis;

CREATE SCHEMA IF NOT EXISTS catalog;  -- 只有 catalog 模块写
CREATE SCHEMA IF NOT EXISTS raw;      -- 只有 rawstore 模块写
CREATE SCHEMA IF NOT EXISTS ops;      -- 采集任务、抓取日志、水位线、ShedLock
