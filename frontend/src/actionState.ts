/** Whether an action the page asked for is running, which its controls wait for */
export type ActionState = { running: boolean };

export type ActionEvent = { type: "ActionStarted" } | { type: "ActionEnded" };

export const idle: ActionState = { running: false };

export function applyEvent(_state: ActionState, event: ActionEvent): ActionState {
  switch (event.type) {
    case "ActionStarted":
      return { running: true };
    case "ActionEnded":
      return { running: false };
  }
}
