import { Logo } from "@/components/icons";
import { TextLink } from "@/components/ui/bits";

export default function NotFound() {
  return (
    <main className="grid min-h-dvh place-items-center px-6 text-center">
      <div>
        <span className="inline-block text-fg-3">
          <Logo size={32} />
        </span>
        <h1 className="mt-6 text-title">This page doesn&apos;t exist</h1>
        <TextLink href="/" className="mt-2 inline-block">
          Back to DoseRunner
        </TextLink>
      </div>
    </main>
  );
}
