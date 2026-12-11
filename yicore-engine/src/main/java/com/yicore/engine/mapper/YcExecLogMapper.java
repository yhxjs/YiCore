/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.yicore.engine.domain.dto.YcMetricsChainAgg;
import com.yicore.engine.domain.dto.YcMetricsDurationBucket;
import com.yicore.engine.domain.dto.YcMetricsOverviewAgg;
import com.yicore.engine.domain.dto.YcMetricsTrendAgg;
import com.yicore.engine.domain.dto.YcTraceQueryDTO;
import com.yicore.engine.domain.dto.YcTraceSummaryAgg;
import com.yicore.engine.domain.dto.YcTraceSummaryQueryDTO;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.security.ResourceAccessService.QueryScope;
import com.yicore.engine.security.FlowResourceSql;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.Date;
import java.util.List;

public interface YcExecLogMapper extends BaseMapper<YcExecLog> {

    /** Recovery must see start records committed after an earlier read in the same transaction. */
    @Select("""
            SELECT *
            FROM yc_exec_log
            WHERE id = #{execId}
               OR trace_id = #{traceId}
            ORDER BY CASE
                WHEN id = #{execId} AND trace_id = #{traceId} THEN 0
                ELSE 1
            END
            LIMIT 1
            FOR UPDATE
            """)
    YcExecLog selectByExecutionIdentity(@Param("execId") Long execId,
                                         @Param("traceId") String traceId);

    @Update("""
            UPDATE yc_exec_log
            SET success = #{success},
                error_msg = #{errorCode},
                response_json = #{responseJson},
                last_event_sequence = #{lastEventSequence},
                trace_status = #{traceStatus},
                end_time = #{completedAt},
                duration_ms = TIMESTAMPDIFF(MICROSECOND, start_time, #{completedAt}) DIV 1000
            WHERE trace_id = #{traceId}
              AND success IS NULL
              AND trace_status IN ('PENDING', 'RUNNING', 'UNKNOWN')
            """)
    int finalizeExecution(@Param("traceId") String traceId,
                          @Param("success") boolean success,
                          @Param("errorCode") String errorCode,
                          @Param("responseJson") String responseJson,
                          @Param("lastEventSequence") long lastEventSequence,
                          @Param("traceStatus") String traceStatus,
                          @Param("completedAt") Instant completedAt);

    @Select("""
            SELECT id, chain_name, chain_version, trace_status, success, start_time
            FROM yc_exec_log
            WHERE unfinished_flag = 1
              AND id > #{cursor}
            ORDER BY id
            LIMIT #{batchSize}
            """)
    List<YcExecLog> selectUnfinishedCandidates(@Param("cursor") long cursor,
                                                @Param("batchSize") int batchSize);

    @Update("""
            UPDATE yc_exec_log
            SET trace_status = 'UNKNOWN'
            WHERE id = #{id}
              AND success IS NULL
              AND trace_status IN ('PENDING', 'RUNNING')
            """)
    int markUnknownIfUnfinished(@Param("id") Long id);

    @Update("""
            <script>
            UPDATE yc_exec_log
            SET trace_status = 'UNKNOWN'
            WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
              AND success IS NULL
              AND trace_status IN ('PENDING', 'RUNNING')
            </script>
            """)
    int markUnknownBatchIfUnfinished(@Param("ids") java.util.Collection<Long> ids);

    @Select("""
            <script>
            SELECT *
            FROM yc_exec_log l
            WHERE 1 = 1
            """ + FlowResourceSql.LOG_SCOPE + """
            <if test="query.traceId != null and query.traceId != ''">
              AND trace_id = #{query.traceId}
            </if>
            <if test="query.chainName != null and query.chainName != ''">
              AND chain_name LIKE CONCAT('%', #{query.chainName}, '%')
            </if>
            <if test="query.success != null">
              AND success = #{query.success}
            </if>
            <if test="query.operatorName != null and query.operatorName != ''">
              AND operator_name LIKE CONCAT('%', #{query.operatorName}, '%')
            </if>
            <if test="query.startTimeFrom != null">
              AND start_time &gt;= #{query.startTimeFrom}
            </if>
            <if test="query.startTimeTo != null">
              AND start_time &lt;= #{query.startTimeTo}
            </if>
            <choose>
              <when test="query.attentionType != null and query.attentionType.name() == 'FAILED'">
                AND success = 0
              </when>
              <when test="query.attentionType != null and query.attentionType.name() == 'SLOW'">
                AND duration_ms IS NOT NULL
                AND duration_ms &gt;= #{slowThresholdMs}
              </when>
              <when test="query.attentionType != null and query.attentionType.name() == 'TRACE_ABNORMAL'">
                AND trace_status IN ('INCOMPLETE', 'UNKNOWN')
              </when>
              <when test="query.attentionType != null and query.attentionType.name() == 'ATTENTION'">
                AND (
                  success = 0
                  OR duration_ms &gt;= #{slowThresholdMs}
                  OR trace_status IN ('INCOMPLETE', 'UNKNOWN')
                )
              </when>
            </choose>
            <choose>
              <when test="query.sortMode != null and query.sortMode.name() == 'RISK'">
                ORDER BY CASE
                  WHEN success = 0 THEN 0
                  WHEN trace_status IN ('INCOMPLETE', 'UNKNOWN') THEN 1
                  WHEN duration_ms &gt;= #{slowThresholdMs} THEN 2
                  ELSE 3
                END,
                start_time DESC, id DESC
              </when>
              <otherwise>
                ORDER BY start_time DESC, id DESC
              </otherwise>
            </choose>
            </script>
            """)
    Page<YcExecLog> selectTracePage(Page<YcExecLog> page,
                                     @Param("query") YcTraceQueryDTO query,
                                     @Param("slowThresholdMs") long slowThresholdMs, @Param("scope") QueryScope scope);

    @Select("""
            <script>
            SELECT
              COUNT(*) AS totalCount,
              COALESCE(SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END), 0) AS failedCount,
              COALESCE(SUM(CASE WHEN duration_ms &gt;= #{slowThresholdMs} THEN 1 ELSE 0 END), 0)
                AS slowCount,
              COALESCE(SUM(CASE WHEN trace_status IN ('INCOMPLETE', 'UNKNOWN')
                THEN 1 ELSE 0 END), 0) AS abnormalCount,
              COALESCE(SUM(CASE WHEN success = 0 OR duration_ms &gt;= #{slowThresholdMs}
                OR trace_status IN ('INCOMPLETE', 'UNKNOWN') THEN 1 ELSE 0 END), 0)
                AS attentionCount
            FROM yc_exec_log l
            WHERE 1 = 1
            """ + FlowResourceSql.LOG_SCOPE + """
            <if test="query.traceId != null and query.traceId != ''">
              AND trace_id = #{query.traceId}
            </if>
            <if test="query.chainName != null and query.chainName != ''">
              AND chain_name LIKE CONCAT('%', #{query.chainName}, '%')
            </if>
            <if test="query.operatorName != null and query.operatorName != ''">
              AND operator_name LIKE CONCAT('%', #{query.operatorName}, '%')
            </if>
            <if test="query.startTimeFrom != null">
              AND start_time &gt;= #{query.startTimeFrom}
            </if>
            <if test="query.startTimeTo != null">
              AND start_time &lt;= #{query.startTimeTo}
            </if>
            </script>
            """)
    YcTraceSummaryAgg selectTraceSummary(@Param("query") YcTraceSummaryQueryDTO query,
                                         @Param("slowThresholdMs") long slowThresholdMs, @Param("scope") QueryScope scope);

    /** 总览单行聚合（success 1/0/null 三态计数 + 已结束样本均值） */
    @Select("""
            <script>
            SELECT
              COUNT(*) AS totalCount,
              SUM(CASE WHEN success = 1 THEN 1 ELSE 0 END) AS successCount,
              SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failCount,
              SUM(CASE WHEN success IS NULL THEN 1 ELSE 0 END) AS runningCount,
              AVG(CASE WHEN success IS NOT NULL AND duration_ms IS NOT NULL THEN duration_ms END) AS avgDurationMs
            FROM yc_exec_log l
            WHERE start_time &gt;= #{startTime} AND start_time &lt; #{endTime}
            """ + FlowResourceSql.LOG_SCOPE + """
            <if test="chainName != null and chainName != ''">AND chain_name = #{chainName}</if>
            <if test="executeMode != null and executeMode != ''">AND execute_mode = #{executeMode}</if>
            </script>
            """)
    YcMetricsOverviewAgg selectOverviewAgg(@Param("startTime") Date startTime,
                                            @Param("endTime") Date endTime,
                                            @Param("chainName") String chainName,
                                            @Param("executeMode") String executeMode, @Param("scope") QueryScope scope);

    /** 已结束执行的有界耗时直方图；0–1000 ms 精确，其上为约 1% 宽度的对数桶。 */
    @Select("""
            <script>
            SELECT
              CASE WHEN duration_ms &lt;= 1000 THEN GREATEST(duration_ms, 0)
                   ELSE 1001 + FLOOR(LOG(duration_ms / 1000.0) / LOG(1.01)) END AS durationBucket,
              COUNT(*) AS bucketCount
            FROM yc_exec_log l
            WHERE start_time &gt;= #{startTime} AND start_time &lt; #{endTime}
            """ + FlowResourceSql.LOG_SCOPE + """
              AND success IS NOT NULL AND duration_ms IS NOT NULL
            <if test="chainName != null and chainName != ''">AND chain_name = #{chainName}</if>
            <if test="executeMode != null and executeMode != ''">AND execute_mode = #{executeMode}</if>
            GROUP BY durationBucket
            ORDER BY durationBucket
            </script>
            """)
    List<YcMetricsDurationBucket> selectDurationBuckets(@Param("startTime") Date startTime,
                                                         @Param("endTime") Date endTime,
                                                         @Param("chainName") String chainName,
                                                         @Param("executeMode") String executeMode, @Param("scope") QueryScope scope);

    /** 按 UTC 整点原点计算趋势分桶序号。 */
    @Select("""
            <script>
            SELECT
              FLOOR(TIMESTAMPDIFF(SECOND, #{bucketOrigin}, start_time) / #{bucketSeconds}) AS bucketIndex,
              COUNT(*) AS totalCount,
              SUM(CASE WHEN success = 1 THEN 1 ELSE 0 END) AS successCount,
              SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failCount,
              AVG(CASE WHEN success IS NOT NULL AND duration_ms IS NOT NULL THEN duration_ms END) AS avgDurationMs
            FROM yc_exec_log l
            WHERE start_time &gt;= #{startTime} AND start_time &lt; #{endTime}
            """ + FlowResourceSql.LOG_SCOPE + """
            <if test="chainName != null and chainName != ''">AND chain_name = #{chainName}</if>
            <if test="executeMode != null and executeMode != ''">AND execute_mode = #{executeMode}</if>
            GROUP BY bucketIndex
            ORDER BY bucketIndex
            </script>
            """)
    List<YcMetricsTrendAgg> selectTrendAgg(@Param("startTime") Date startTime,
                                            @Param("endTime") Date endTime,
                                            @Param("chainName") String chainName,
                                            @Param("executeMode") String executeMode,
                                            @Param("bucketOrigin") Date bucketOrigin,
                                            @Param("bucketSeconds") long bucketSeconds, @Param("scope") QueryScope scope);

    /** 链 TopN 聚合（按 totalCount 降序） */
    @Select("""
            <script>
            SELECT
              chain_name AS chainName,
              COUNT(*) AS totalCount,
              SUM(CASE WHEN success = 1 THEN 1 ELSE 0 END) AS successCount,
              SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failCount,
              AVG(CASE WHEN success IS NOT NULL AND duration_ms IS NOT NULL THEN duration_ms END) AS avgDurationMs
            FROM yc_exec_log l
            WHERE start_time &gt;= #{startTime} AND start_time &lt; #{endTime}
            """ + FlowResourceSql.LOG_SCOPE + """
            <if test="chainName != null and chainName != ''">AND chain_name = #{chainName}</if>
            <if test="executeMode != null and executeMode != ''">AND execute_mode = #{executeMode}</if>
            GROUP BY chain_name
            ORDER BY totalCount DESC
            LIMIT #{topN}
            </script>
            """)
    List<YcMetricsChainAgg> selectChainAgg(@Param("startTime") Date startTime,
                                            @Param("endTime") Date endTime,
                                            @Param("chainName") String chainName,
                                            @Param("executeMode") String executeMode,
                                            @Param("topN") Integer topN, @Param("scope") QueryScope scope);

    /** 指定链集合的有界耗时直方图。 */
    @Select("""
            <script>
            SELECT
              chain_name AS groupKey,
              CASE WHEN duration_ms &lt;= 1000 THEN GREATEST(duration_ms, 0)
                   ELSE 1001 + FLOOR(LOG(duration_ms / 1000.0) / LOG(1.01)) END AS durationBucket,
              COUNT(*) AS bucketCount
            FROM yc_exec_log l
            WHERE start_time &gt;= #{startTime} AND start_time &lt; #{endTime}
            """ + FlowResourceSql.LOG_SCOPE + """
              AND success IS NOT NULL AND duration_ms IS NOT NULL
              AND chain_name IN
              <foreach collection="chainNames" item="c" open="(" separator="," close=")">#{c}</foreach>
            <if test="chainName != null and chainName != ''">AND chain_name = #{chainName}</if>
            <if test="executeMode != null and executeMode != ''">AND execute_mode = #{executeMode}</if>
            GROUP BY groupKey, durationBucket
            ORDER BY groupKey, durationBucket
            </script>
            """)
    List<YcMetricsDurationBucket> selectChainDurationBuckets(@Param("startTime") Date startTime,
                                                              @Param("endTime") Date endTime,
                                                              @Param("chainNames") List<String> chainNames,
                                                              @Param("chainName") String chainName,
                                                              @Param("executeMode") String executeMode, @Param("scope") QueryScope scope);
}
