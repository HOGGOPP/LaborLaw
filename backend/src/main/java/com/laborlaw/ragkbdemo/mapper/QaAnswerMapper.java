package com.laborlaw.ragkbdemo.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface QaAnswerMapper extends BaseMapper<QaAnswer> {

    @Select("""
            SELECT a.*
            FROM qa_answer a
            JOIN qa_message m ON m.id = a.question_message_id
            WHERE a.public_id = #{publicId}
              AND m.session_id = #{sessionId}
            LIMIT 1
            """)
    QaAnswer selectByPublicIdAndSessionId(
            @Param("publicId") String publicId,
            @Param("sessionId") long sessionId);
}
