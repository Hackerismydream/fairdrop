import { useEffect } from 'react';

/** 每个页面一个标题，读屏和浏览器标签页都看得到。 */
export function useDocumentTitle(title: string): void {
  useEffect(() => {
    document.title = `${title} · FairDrop`;
  }, [title]);
}
