package com.fairdrop.draw;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.cursor.Cursor;
import org.apache.ibatis.mapping.ResultSetType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Consumer;

@Mapper
interface RegistrationCursor extends EntrySource {
    @Select("SELECT user_id,sku_id FROM fd_registration WHERE drop_id=#{dropId}")
    @Options(fetchSize = Integer.MIN_VALUE, resultSetType = ResultSetType.FORWARD_ONLY)
    Cursor<Registration> scan(long dropId);

    default void read(long dropId, Consumer<Registration> consumer) {
        try (var cursor = scan(dropId)) {
            cursor.forEach(consumer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
