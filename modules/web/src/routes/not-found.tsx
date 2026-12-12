import { Link } from "@tanstack/react-router";

import { EmptyState } from "@/components/console/EmptyState";
import { sdkButtonClass } from "@/components/sdk/styles";
import { Button } from "@ui-sdk/react/button";

export function NotFoundPage() {
  return (
    <main className="p-6">
      <EmptyState
        title="Not found"
        description="That page does not exist."
        action={
          <Button render={<Link to="/console" />} className={sdkButtonClass("outline")}>
            Go home
          </Button>
        }
      />
    </main>
  );
}
