/** [items] with the one at [index] moved [by] places, which the caller keeps within the list */
export function moved(items: string[], index: number, by: number): string[] {
  const order = [...items];
  const [item] = order.splice(index, 1);
  order.splice(index + by, 0, item);
  return order;
}
