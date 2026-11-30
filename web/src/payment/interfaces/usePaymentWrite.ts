import { onlineManager, useMutation } from '@tanstack/react-query';
import { getSessionVersion } from '../../api/session';
import { useSkin } from '../../theme/SkinContext';

const online = () => onlineManager.isOnline() && navigator.onLine;

export function usePaymentWrite<T>(onSettled: () => void) {
  const c = useSkin().skin.copy.payment;
  const scope = getSessionVersion();
  const mutation = useMutation({
    mutationFn: (send: () => Promise<T>) => send(),
    networkMode: 'always',
    retry: false,
    onSettled,
  });
  function run(send: () => Promise<T>, onSuccess?: (result: T) => void) {
    // 断网点击即作废。即使在 mutation 开始前重连或换号，也不能补发这个意图。
    const connected = online();
    mutation.mutate(() => {
      if (!connected || !online()) throw new Error(c.offline);
      if (scope !== getSessionVersion()) throw new Error(c.accountChanged);
      return send();
    }, { onSuccess });
  }
  return { run, error: mutation.error, pending: mutation.isPending, reset: mutation.reset };
}
