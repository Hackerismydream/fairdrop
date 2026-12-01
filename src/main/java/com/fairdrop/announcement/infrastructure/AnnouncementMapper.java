package com.fairdrop.announcement.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairdrop.announcement.domain.Announcement;

import org.apache.ibatis.annotations.Mapper;

@Mapper
interface AnnouncementMapper extends BaseMapper<Announcement> {}
