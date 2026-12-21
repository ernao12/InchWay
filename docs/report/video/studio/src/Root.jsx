// 合成入口：时间轴从 public 目录（build/demo-video/film）的 timeline.json 读取
import { Composition, staticFile } from 'remotion';
import { Film } from './Film.jsx';

const calculateMetadata = async ({ props }) => {
  const tl = await fetch(staticFile('timeline.json')).then((r) => r.json());
  const fps = props.fps ?? tl.fps;
  return { durationInFrames: Math.round(tl.duration * fps), fps, width: tl.width, height: tl.height, props: { ...props, tl } };
};

export const Root = () => (
  <Composition id="Film" component={Film} durationInFrames={600} fps={60} width={1920} height={1080}
    defaultProps={{ tl: null }} calculateMetadata={calculateMetadata} />
);
