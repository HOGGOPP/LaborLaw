package com.laborlaw.ragkbdemo.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.laborlaw.ragkbdemo.entity.QaSession;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface QaSessionMapper extends BaseMapper<QaSession> {
    @Select("""
            SELECT * FROM qa_session
            WHERE public_id = #{publicId}
            FOR UPDATE
            """)
    QaSession selectByPublicIdForUpdate(@Param("publicId") String publicId);
}
