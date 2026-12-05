/** Team-chat @mentions: names are typed as "@Full Name"; the ids travel alongside the text. */
export interface Mentionable { userId: number; name: string }

const escape = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

// Longest first, so "@Ravi Kumar" is never read as "@Ravi".
const pattern = (people: Mentionable[]) => {
  const names = [...people].sort((a, b) => b.name.length - a.name.length).map((p) => escape(p.name));
  return names.length ? new RegExp(`(@(?:${names.join('|')})(?![\\p{L}\\p{N}]))`, 'u') : null;
};

/** The text cut into plain pieces and mention pieces (the odd positions). */
export const splitMentions = (text: string, people: Mentionable[]): string[] => {
  const re = pattern(people);
  return re ? text.split(re) : [text];
};

export const mentionedIds = (text: string, people: Mentionable[]): number[] => {
  const found = new Set(splitMentions(text, people).filter((_, i) => i % 2 === 1).map((m) => m.slice(1)));
  return people.filter((p) => found.has(p.name)).map((p) => p.userId);
};
