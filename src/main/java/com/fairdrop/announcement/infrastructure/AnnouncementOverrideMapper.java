package com.fairdrop.announcement.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairdrop.announcement.domain.AnnouncementOverride;

import org.apache.ibatis.annotations.Mapper;

@Mapper
interface AnnouncementOverrideMapper extends BaseMapper<AnnouncementOverride> {}
