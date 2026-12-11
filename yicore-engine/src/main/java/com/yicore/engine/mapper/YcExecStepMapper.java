/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.domain.dto.YcMetricsNodeAgg;
import com.yicore.engine.domain.dto.YcMetricsDurationBucket;
import com.yicore.engine.domain.dto.YcDecisionRuleMetricAgg;
import com.yicore.engine.domain.po.YcExecStep;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import com.yicore.engine.security.ResourceAccessService.QueryScope;
import com.yicore.engine.security.FlowResourceSql;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Date;
import java.util.List;

public interface YcExecStepMapper extends BaseMapper<YcExecStep> {

    @Insert("""
            INSERT INTO yc_exec_step (
                id, exec_id, trace_id, step_order, node_id, node_name, node_type,
                event_type, attempt, chain_code, chain_version, detail_json, success,
                error_msg, start_time, end_time, duration_ms, context_snapshot
            ) VALUES (
                #{id}, #{execId}, #{traceId}, #{stepOrder}, #{nodeId}, #{nodeName}, #{nodeType},
                #{eventType}, #{attempt}, #{chainCode}, #{chainVersion}, #{detailJson}, #{success},
                #{errorMsg}, #{startTime}, #{endTime}, #{durationMs}, #{contextSnapshot}
            )
            ON DUPLICATE KEY UPDATE id = id
            """)
    @Options(timeout = 2)
    int insertBySequenceIfAbsent(YcExecStep step);

    /** 批量写入（保持单行"同序号幂等跳过"语义）；trace 会话按批次 flush 以减少同步 INSERT 次数。 */
    @Insert("""
            <script>
            INSERT INTO yc_exec_step (
                id, exec_id, trace_id, step_order, node_id, node_name, node_type,
                event_type, attempt, chain_code, chain_version, detail_json, success,
                error_msg, start_time, end_time, duration_ms, context_snapshot
            ) VALUES
            <foreach collection="steps" item="step" separator=",">
            (
                #{step.id}, #{step.execId}, #{step.traceId}, #{step.stepOrder}, #{step.nodeId}, #{step.nodeName}, #{step.nodeType},
                #{step.eventType}, #{step.attempt}, #{step.chainCode}, #{step.chainVersion}, #{step.detailJson}, #{step.success},
                #{step.errorMsg}, #{step.startTime}, #{step.endTime}, #{step.durationMs}, #{step.contextSnapshot}
            )
            </foreach>
            ON DUPLICATE KEY UPDATE id = id
            </script>
            """)
    @Options(timeout = 2)
    int insertBatchBySequenceIfAbsent(@Param("steps") List<YcExecStep> steps);

    /** 按所属链与节点聚合终态事件，分组后再编码关联键，避免逐事件构造 JSON。 */
    @Select("""
            <script>
            SELECT
              JSON_UNQUOTE(JSON_ARRAY(s.chainCode, s.nodeId)) AS nodeKey,
              s.chainCode,
              s.nodeId,
              MAX(s.nodeName) AS nodeName,
              MAX(s.nodeType) AS nodeType,
              SUM(s.totalCount) AS totalCount,
              SUM(s.failCount) AS failCount,
              SUM(s.durationSum) / NULLIF(SUM(s.durationCount), 0) AS avgDurationMs
            FROM (
              SELECT s.chain_code COLLATE utf8mb4_0900_bin AS chainCode,
                     s.node_id COLLATE utf8mb4_0900_bin AS nodeId,
                     MAX(s.node_name) AS nodeName, MAX(s.node_type) AS nodeType,
                     COUNT(*) AS totalCount,
                     SUM(CASE WHEN s.success = 0 THEN 1 ELSE 0 END) AS failCount,
                     SUM(s.duration_ms) AS durationSum,
                     COUNT(s.duration_ms) AS durationCount
              FROM yc_exec_log l
              STRAIGHT_JOIN yc_exec_step s FORCE INDEX (idx_yc_exec_step_metrics) ON s.exec_id = l.id
              WHERE l.start_time &gt;= #{startTime} AND l.start_time &lt; #{endTime}
              """ + FlowResourceSql.LOG_SCOPE + FlowResourceSql.STEP_SCOPE + """
                AND s.event_type IN ('NODE_SUCCEEDED', 'NODE_FAILED')
              <if test="chainName != null and chainName != ''">AND l.chain_name = #{chainName}</if>
              <if test="executeMode != null and executeMode != ''">AND l.execute_mode = #{executeMode}</if>
              GROUP BY chainCode, nodeId
              UNION ALL
              SELECT s.chain_code COLLATE utf8mb4_0900_bin AS chainCode,
                     s.node_id COLLATE utf8mb4_0900_bin AS nodeId,
                     MAX(s.node_name) AS nodeName, MAX(s.node_type) AS nodeType,
                     COUNT(*) AS totalCount,
                     SUM(CASE WHEN s.success = 0 THEN 1 ELSE 0 END) AS failCount,
                     SUM(s.duration_ms) AS durationSum,
                     COUNT(s.duration_ms) AS durationCount
              <choose>
                <when test="archiveFirst">
                  FROM yc_exec_step_archive s
                  STRAIGHT_JOIN yc_exec_log l ON l.id = s.exec_id
                </when>
                <otherwise>
                  FROM yc_exec_log l
                  STRAIGHT_JOIN yc_exec_step_archive s ON s.exec_id = l.id
                </otherwise>
              </choose>
              WHERE l.start_time &gt;= #{startTime} AND l.start_time &lt; #{endTime}
              """ + FlowResourceSql.LOG_SCOPE + FlowResourceSql.STEP_SCOPE + """
                AND s.event_type IN ('NODE_SUCCEEDED', 'NODE_FAILED')
                AND s.terminal_at &gt;= #{startTime}
                AND NOT EXISTS (SELECT 1 FROM yc_exec_step hot WHERE hot.id = s.id)
              <if test="chainName != null and chainName != ''">AND l.chain_name = #{chainName}</if>
              <if test="executeMode != null and executeMode != ''">AND l.execute_mode = #{executeMode}</if>
              GROUP BY chainCode, nodeId
            ) s
            GROUP BY chainCode, nodeId
            ORDER BY
            <choose>
              <when test="orderBy == 'failCount'">failCount</when>
              <otherwise>avgDurationMs</otherwise>
            </choose> DESC
            LIMIT #{topN}
            </script>
            """)
    List<YcMetricsNodeAgg> selectNodeAgg(@Param("startTime") Date startTime,
                                         @Param("endTime") Date endTime,
                                         @Param("chainName") String chainName,
                                         @Param("executeMode") String executeMode,
                                         @Param("orderBy") String orderBy,
                                         @Param("topN") Integer topN,
                                         @Param("archiveFirst") boolean archiveFirst,
                                         @Param("scope") QueryScope scope,
                                         @Param("internalScope") QueryScope internalScope);

    /** Decision summaries establish the denominator; rule rows contain only stable IDs and static result codes. */
    @Select("""
            <script>
            WITH decision_events AS (
              SELECT s.chain_code AS chainCode, s.chain_version AS chainVersion, s.node_id AS nodeId,
                     s.node_name AS nodeName, s.detail_json AS detailJson
              FROM yc_exec_log l
              STRAIGHT_JOIN yc_exec_step s FORCE INDEX (idx_yc_exec_step_metrics) ON s.exec_id = l.id
              WHERE l.start_time &gt;= #{startTime} AND l.start_time &lt; #{endTime}
              """ + FlowResourceSql.LOG_SCOPE + FlowResourceSql.STEP_SCOPE + """
                AND s.event_type = 'DECISION_EVALUATED'
              <if test="chainName != null and chainName != ''">AND l.chain_name = #{chainName}</if>
              <if test="executeMode != null and executeMode != ''">AND l.execute_mode = #{executeMode}</if>
              UNION ALL
              SELECT s.chain_code AS chainCode, s.chain_version AS chainVersion, s.node_id AS nodeId,
                     s.node_name AS nodeName, s.detail_json AS detailJson
              FROM yc_exec_log l
              STRAIGHT_JOIN yc_exec_step_archive s ON s.exec_id = l.id
              WHERE l.start_time &gt;= #{startTime} AND l.start_time &lt; #{endTime}
              """ + FlowResourceSql.LOG_SCOPE + FlowResourceSql.STEP_SCOPE + """
                AND s.terminal_at &gt;= #{startTime}
                AND s.event_type = 'DECISION_EVALUATED'
                AND NOT EXISTS (SELECT 1 FROM yc_exec_step hot WHERE hot.id = s.id)
              <if test="chainName != null and chainName != ''">AND l.chain_name = #{chainName}</if>
              <if test="executeMode != null and executeMode != ''">AND l.execute_mode = #{executeMode}</if>
            ), evaluation_counts AS (
              SELECT chainCode, chainVersion, nodeId,
                     SUM(CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(detailJson, '$.decisionEvaluationStart')) = 'true' THEN 1 ELSE 0 END) AS evaluationCount
              FROM decision_events GROUP BY chainCode, chainVersion, nodeId
            ), rule_counts AS (
              SELECT chainCode, chainVersion, nodeId, MAX(nodeName) AS nodeName,
                     JSON_UNQUOTE(JSON_EXTRACT(detailJson, '$.decisionRuleId')) AS ruleId,
                     COALESCE(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(detailJson, '$.decisionResultCode')), ''), 'UNSPECIFIED') AS resultCode,
                     COALESCE(JSON_UNQUOTE(JSON_EXTRACT(detailJson, '$.decisionHitPolicy')), 'UNKNOWN') AS hitPolicy,
                     SUM(CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(detailJson, '$.decisionRuleHit')) = 'true' THEN 1 ELSE 0 END) AS matchedCount,
                     SUM(CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(detailJson, '$.decisionRuleSelected')) = 'true' THEN 1 ELSE 0 END) AS selectedCount
              FROM decision_events
              WHERE JSON_EXTRACT(detailJson, '$.decisionRuleId') IS NOT NULL
                AND (JSON_UNQUOTE(JSON_EXTRACT(detailJson, '$.decisionEvaluationSummary')) &lt;&gt; 'true'
                  OR JSON_UNQUOTE(JSON_EXTRACT(detailJson, '$.decisionRuleId')) = 'DEFAULT')
              GROUP BY chainCode, chainVersion, nodeId, ruleId, resultCode, hitPolicy
            )
            SELECT r.chainCode, r.chainVersion, r.nodeId, r.nodeName, r.ruleId, r.resultCode, r.hitPolicy,
                   r.matchedCount, r.selectedCount, e.evaluationCount
            FROM rule_counts r JOIN evaluation_counts e
              ON e.chainCode = r.chainCode AND e.chainVersion = r.chainVersion AND e.nodeId = r.nodeId
            ORDER BY r.selectedCount DESC, r.chainCode, r.chainVersion DESC, r.ruleId
            LIMIT #{topN}
            </script>
            """)
    List<YcDecisionRuleMetricAgg> selectDecisionRuleMetrics(@Param("startTime") Date startTime,
            @Param("endTime") Date endTime, @Param("chainName") String chainName,
            @Param("executeMode") String executeMode, @Param("topN") Integer topN,
            @Param("scope") QueryScope scope, @Param("internalScope") QueryScope internalScope);

    /** 指定节点的有界耗时直方图，合并热表与永久归档表。 */
    @Select("""
            <script>
            SELECT
              JSON_UNQUOTE(JSON_ARRAY(chainCode, nodeId)) AS groupKey,
              durationBucket,
              SUM(bucketCount) AS bucketCount
            FROM (
              SELECT
                s.chain_code COLLATE utf8mb4_0900_bin AS chainCode,
                s.node_id COLLATE utf8mb4_0900_bin AS nodeId,
                CASE WHEN s.duration_ms &lt;= 1000 THEN GREATEST(s.duration_ms, 0)
                     ELSE 1001 + FLOOR(LOG(s.duration_ms / 1000.0) / LOG(1.01)) END AS durationBucket,
                COUNT(*) AS bucketCount
              FROM yc_exec_log l
              STRAIGHT_JOIN yc_exec_step s FORCE INDEX (idx_yc_exec_step_metrics) ON s.exec_id = l.id
              WHERE l.start_time &gt;= #{startTime} AND l.start_time &lt; #{endTime}
              """ + FlowResourceSql.LOG_SCOPE + FlowResourceSql.STEP_SCOPE + """
                AND s.event_type IN ('NODE_SUCCEEDED', 'NODE_FAILED')
                AND s.duration_ms IS NOT NULL
                AND (s.chain_code COLLATE utf8mb4_0900_bin,
                     s.node_id COLLATE utf8mb4_0900_bin) IN
                <foreach collection="nodeKeys" item="k" open="(" separator="," close=")">
                  (JSON_UNQUOTE(JSON_EXTRACT(#{k}, '$[0]')), JSON_UNQUOTE(JSON_EXTRACT(#{k}, '$[1]')))
                </foreach>
              <if test="chainName != null and chainName != ''">AND l.chain_name = #{chainName}</if>
              <if test="executeMode != null and executeMode != ''">AND l.execute_mode = #{executeMode}</if>
              GROUP BY chainCode, nodeId, durationBucket
              UNION ALL
              SELECT
                s.chain_code COLLATE utf8mb4_0900_bin AS chainCode,
                s.node_id COLLATE utf8mb4_0900_bin AS nodeId,
                CASE WHEN s.duration_ms &lt;= 1000 THEN GREATEST(s.duration_ms, 0)
                     ELSE 1001 + FLOOR(LOG(s.duration_ms / 1000.0) / LOG(1.01)) END AS durationBucket,
                COUNT(*) AS bucketCount
              <choose>
                <when test="archiveFirst">
                  FROM yc_exec_step_archive s
                  STRAIGHT_JOIN yc_exec_log l ON l.id = s.exec_id
                </when>
                <otherwise>
                  FROM yc_exec_log l
                  STRAIGHT_JOIN yc_exec_step_archive s ON s.exec_id = l.id
                </otherwise>
              </choose>
              WHERE l.start_time &gt;= #{startTime} AND l.start_time &lt; #{endTime}
              """ + FlowResourceSql.LOG_SCOPE + FlowResourceSql.STEP_SCOPE + """
                AND s.event_type IN ('NODE_SUCCEEDED', 'NODE_FAILED')
                AND s.duration_ms IS NOT NULL
                AND s.terminal_at &gt;= #{startTime}
                AND NOT EXISTS (SELECT 1 FROM yc_exec_step hot WHERE hot.id = s.id)
                AND (s.chain_code COLLATE utf8mb4_0900_bin,
                     s.node_id COLLATE utf8mb4_0900_bin) IN
                <foreach collection="nodeKeys" item="k" open="(" separator="," close=")">
                  (JSON_UNQUOTE(JSON_EXTRACT(#{k}, '$[0]')), JSON_UNQUOTE(JSON_EXTRACT(#{k}, '$[1]')))
                </foreach>
              <if test="chainName != null and chainName != ''">AND l.chain_name = #{chainName}</if>
              <if test="executeMode != null and executeMode != ''">AND l.execute_mode = #{executeMode}</if>
              GROUP BY chainCode, nodeId, durationBucket
            ) tierBuckets
            GROUP BY chainCode, nodeId, durationBucket
            ORDER BY chainCode, nodeId, durationBucket
            </script>
            """)
    List<YcMetricsDurationBucket> selectNodeDurationBuckets(@Param("startTime") Date startTime,
                                                             @Param("endTime") Date endTime,
                                                             @Param("nodeKeys") List<String> nodeKeys,
                                                             @Param("chainName") String chainName,
                                                             @Param("executeMode") String executeMode,
                                                             @Param("archiveFirst") boolean archiveFirst,
                                         @Param("scope") QueryScope scope,
                                         @Param("internalScope") QueryScope internalScope);
}
