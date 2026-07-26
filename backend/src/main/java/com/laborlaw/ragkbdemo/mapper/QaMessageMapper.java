package com.laborlaw.ragkbdemo.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.laborlaw.ragkbdemo.entity.QaMessage;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface QaMessageMapper extends BaseMapper<QaMessage> {
    @Select("""
            SELECT * FROM qa_message
            WHERE session_id = #{sessionId}
              AND client_request_id = #{clientRequestId}
            LIMIT 1
            """)
    QaMessage selectIdempotentQuestion(
            @Param("sessionId") long sessionId,
            @Param("clientRequestId") String clientRequestId);

    @Select("""
            SELECT COALESCE(MAX(seq_no), 0)
            FROM qa_message
            WHERE session_id = #{sessionId}
            """)
    int selectMaxSequence(@Param("sessionId") long sessionId);
}
