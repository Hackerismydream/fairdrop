package com.fairdrop.registration;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.cursor.Cursor;
import org.apache.ibatis.mapping.ResultSetType;

@Mapper
interface RegistrationCursor {
    @Select("SELECT user_id,sku_id FROM fd_registration WHERE drop_id=#{dropId}")
    @Options(fetchSize = Integer.MIN_VALUE, resultSetType = ResultSetType.FORWARD_ONLY)
    Cursor<ScannedRegistration> scan(long dropId);
}
