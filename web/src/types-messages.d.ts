declare module "#messages/*" {
  import type { MessageKey } from "@/lib/i18n/messages-en";
  const messages: Readonly<Record<MessageKey, string>>;
  export default messages;
}
