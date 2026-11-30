package com.fairdrop.announcement.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairdrop.announcement.domain.AnnouncementCheck;

import org.apache.ibatis.annotations.Mapper;

@Mapper
interface AnnouncementCheckMapper extends BaseMapper<AnnouncementCheck> {}
