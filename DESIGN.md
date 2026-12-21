---
name: ClinicBook 网上预约平台
description: 按科室和医生查找出诊时段
colors:
  primary: "#1262cf"
  deep: "#074fae"
  ink: "#152d4b"
  muted: "#586d84"
  wash: "#f3f7fc"
  surface: "#ffffff"
  line: "#e1e9f3"
  available: "#06775c"
  standby: "#995313"
  danger: "#b33838"
typography:
  display:
    fontFamily: "Segoe UI, Microsoft YaHei, PingFang SC, sans-serif"
    fontSize: "32px"
    fontWeight: 700
    lineHeight: 1.35
  body:
    fontFamily: "Segoe UI, Microsoft YaHei, PingFang SC, sans-serif"
    fontSize: "16px"
    fontWeight: 400
    lineHeight: 1.5
rounded:
  control: "8px"
  panel: "14px"
  dialog: "16px"
spacing:
  small: "8px"
  standard: "16px"
  panel: "30px"
components:
  button-primary:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.surface}"
    rounded: "{rounded.control}"
    padding: "8px 17px"
  button-primary-hover:
    backgroundColor: "{colors.deep}"
---

# ClinicBook 网上预约平台

## Overview

电脑端患者可以搜索医生或科室，比较七天出诊安排。选定日期后，先看医生和上下午班次，再看时段、余号和候补入口。核对就诊人和截止时间后才提交。

## Colors

蓝色标记当前日期、科室和主要操作。日历里绿色表示有号，琥珀色表示可候补。危险操作在核对时使用红色。

## Typography

桌面端标题 32 像素，科室名 22 像素，医生姓名 19 像素，时段 17 像素。时间采用等宽数字，窄屏保留完整起止时间。

## Layout

内容宽度上限 1200 像素。桌面左侧切换科室和医生，右侧排列七天日历和出诊班次。宽度不超过 810 像素时，目录移到日历上方。小屏上每行显示两个时段。

## Elevation & Depth

排班在同一平面内用细线分组。搜索结果和核对窗口使用投影。关闭核对窗口不提交挂号。

## Shapes

时段和日期使用 8 像素圆角。圆形头像只作示意，医院建筑和图标使用随应用提供的 SVG。

## Components

搜索框、目录、周历、医生班次、挂退号时间表和核对窗口见[页面结构](src/main/resources/static/index.html)及[样式](src/main/resources/static/clinic.css)。搜索结果同时标注医生所属科室。筛选医生后，周历只统计该医生的时段。

## Do's and Don'ts

- 在同一个时段按钮内显示时间、余号和操作。
- 同时用文字和颜色标出号满、未放号与已截止。
- 不要把查询失败当成已满。
- 不要根据插画补写医生职称、诊费和真实院区信息。
