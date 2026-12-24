import { Tooltip } from 'antd';
import { ClockCircleOutlined } from '@ant-design/icons';
import { isCalibrated, useServerNow } from '../lib/serverClock';
import { toBusinessTimeString } from '../lib/time';

/** 显示当前的服务端时间（北京时间），说明倒计时按它算。 */
export function ServerTimeChip() {
  const now = useServerNow();
  const text = toBusinessTimeString(now).slice(11, 19);
  return (
    <Tooltip title="倒计时按服务端时间计算，和你手机上的时间可能差几秒">
      <span className="fd-chip" tabIndex={0}>
        <ClockCircleOutlined aria-hidden="true" />
        <span>服务端时间 {isCalibrated() ? text : '校准中'}</span>
      </span>
    </Tooltip>
  );
}
