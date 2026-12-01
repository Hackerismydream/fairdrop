package com.fairdrop.draw;

import java.util.Optional;

/** 可选的公示文件顶层字段。实现只读取发布时保存的内容。 */
public interface PublicationSection {
    String name();
    Optional<?> content(long dropId);
}
