import { useReducer } from "react";
import { applyEvent, idle } from "./actionState";

/** Runs an action as `useAction` does, for a component that only asks for one */
export type RunAction = (action: () => Promise<void>) => Promise<void>;

/**
 * Runs an action and then `reload`, whether or not the action worked, since a failure usually
 * means the page was out of date. A failure of either is passed to `onError`. Actions run one at
 * a time, so one asked for while another runs is ignored. `run` resolves to whether the action
 * worked and the page was brought up to date after it.
 */
export function useAction(
  onError: (message: string) => void,
  reload: () => Promise<void>,
): { running: boolean; run: (action: () => Promise<void>) => Promise<boolean> } {
  const [state, dispatch] = useReducer(applyEvent, idle);

  async function run(action: () => Promise<void>): Promise<boolean> {
    if (state.running) {
      return false;
    }
    dispatch({ type: "ActionStarted" });
    let worked = true;

    try {
      await action();
    } catch (error) {
      worked = false;
      onError((error as Error).message);
    }

    try {
      await reload();
    } catch (error) {
      worked = false;
      onError((error as Error).message);
    } finally {
      dispatch({ type: "ActionEnded" });
    }
    return worked;
  }

  return { running: state.running, run };
}
