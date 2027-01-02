"use client";

import { Suspense, use } from "react";

import RequireAuth from "@/components/providers/require-auth";
import { ChatView } from "@/components/chat/chat-view";

function ChatPageContent({
  params,
}: {
  params: Promise<{ repoId: string }>;
}) {
  const { repoId } = use(params);

  return (
    <RequireAuth>
      <ChatView repoId={repoId} />
    </RequireAuth>
  );
}

export default function ChatPage({
  params,
}: {
  params: Promise<{ repoId: string }>;
}) {
  return (
    <Suspense fallback={null}>
      <ChatPageContent params={params} />
    </Suspense>
  );
}
