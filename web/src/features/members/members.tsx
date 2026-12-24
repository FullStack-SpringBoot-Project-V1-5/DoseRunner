"use client";

import { clsx } from "clsx";
import { useState, type FormEvent } from "react";
import { toast } from "sonner";

import { ChevronDownIcon, MembersIcon, PlusIcon } from "@/components/icons";
import { useShell } from "@/components/shell/context";
import { PageHeader, Scroll } from "@/components/shell/page";
import { Avatar, Chip, Field, Input, LoadError, SkeletonRows, Switch } from "@/components/ui/bits";
import { Button } from "@/components/ui/button";
import { Dialog, DialogFooter, Menu, MenuCheckItem, MenuContent, MenuTrigger, useDialogFor } from "@/components/ui/overlay";
import { ROLE_LABEL } from "@/lib/access";
import { ROLES, type Role, type User } from "@/lib/contract";
import { useCreateUser, useSetEnabled, useSetRoles, useUsers } from "@/lib/queries";

export function Members() {
  const { data: users, error, refetch } = useUsers();
  const adding = useDialogFor<true>();

  return (
    <>
      <PageHeader icon={<MembersIcon />} title="Members">
        <Button variant="primary" size="sm" onClick={() => adding.show(true)}>
          <PlusIcon /> Add member
        </Button>
      </PageHeader>
      <Scroll>
        {!users ? (
          error ? <LoadError error={error} retry={() => void refetch()} /> : <SkeletonRows />
        ) : (
          <ul className="py-2">
            {users.map((user) => (
              <Member key={user.id} user={user} />
            ))}
          </ul>
        )}
      </Scroll>
      {adding.subject && <AddMember key={adding.opening} {...adding.props} />}
    </>
  );
}

function toggle(roles: readonly Role[], role: Role): Role[] {
  return ROLES.filter((r) => (r === role ? !roles.includes(r) : roles.includes(r)));
}

function Member({ user }: { user: User }) {
  const { me } = useShell();
  const setRoles = useSetRoles();
  const setEnabled = useSetEnabled();
  const self = user.id === me.id;
  const roles = setRoles.isPending ? setRoles.variables.roles : user.roles;

  return (
    <li className="mx-2 flex min-h-12 items-center gap-3 rounded-lg px-3 transition-colors duration-100 hover:bg-hover">
      <span className={clsx("flex min-w-0 flex-1 items-center gap-3", !user.enabled && "opacity-50")}>
        <Avatar name={user.username} size={24} />
        <span className="truncate font-medium text-fg">{user.username}</span>
        {self && <span className="text-fg-3">You</span>}
        {!user.enabled && <Chip>Disabled</Chip>}
      </span>
      <Menu>
        <MenuTrigger asChild>
          <Button variant="ghost" size="sm" aria-label={`Roles of ${user.username}`}>
            <span className="max-w-[40vw] truncate">{roles.map((role) => ROLE_LABEL[role]).join(", ")}</span>
            <ChevronDownIcon />
          </Button>
        </MenuTrigger>
        <MenuContent align="end">
          {ROLES.map((role) => {
            const checked = roles.includes(role);
            // identity-service needs at least one role, and an admin who drops their own role locks themself out.
            const locked = checked && (roles.length === 1 || (self && role === "ADMIN"));
            return (
              <MenuCheckItem
                key={role}
                checked={checked}
                disabled={locked}
                onSelect={(event) => event.preventDefault()}
                onCheckedChange={() => setRoles.mutate({ id: user.id, roles: toggle(roles, role) })}
              >
                {ROLE_LABEL[role]}
              </MenuCheckItem>
            );
          })}
        </MenuContent>
      </Menu>
      <span className={clsx("flex w-[30px]", self && "invisible")}>
        <Switch
          label={`${user.username} can log in`}
          checked={setEnabled.isPending ? setEnabled.variables.enabled : user.enabled}
          onChange={(enabled) => setEnabled.mutate({ id: user.id, enabled })}
        />
      </span>
    </li>
  );
}

function AddMember({ open, onOpenChange }: { open: boolean; onOpenChange: (open: boolean) => void }) {
  const create = useCreateUser();
  const [roles, setRoles] = useState<Role[]>(["NURSE"]);

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    create.mutate(
      { username: String(form.get("username")), password: String(form.get("password")), roles },
      {
        onSuccess: (user) => {
          onOpenChange(false);
          toast.success(`${user.username} can now log in`);
        },
      },
    );
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange} title="Add member" description="Give them the username and password yourself; DoseRunner sends no email.">
      <form onSubmit={submit}>
        <div className="space-y-4 px-5 py-4">
          <Field label="Username">
            <Input name="username" autoFocus required minLength={3} maxLength={32} autoCapitalize="none" autoComplete="off" spellCheck={false} />
          </Field>
          <Field label="Password" hint="8 characters or more, with letters and digits, without the username">
            <Input name="password" type="password" required minLength={8} maxLength={72} autoComplete="new-password" />
          </Field>
          <fieldset>
            <legend className="mb-1.5 text-mini font-medium text-fg-2">Roles</legend>
            <div className="flex flex-wrap gap-1.5">
              {ROLES.map((role) => {
                const on = roles.includes(role);
                return (
                  <button
                    key={role}
                    type="button"
                    aria-pressed={on}
                    onClick={() => setRoles((old) => toggle(old, role))}
                    className={clsx(
                      "h-7 rounded-full border px-3 text-mini font-medium transition-colors duration-100",
                      on ? "border-accent bg-accent/20 text-fg" : "border-line text-fg-3 hover:text-fg-2",
                    )}
                  >
                    {ROLE_LABEL[role]}
                  </button>
                );
              })}
            </div>
          </fieldset>
        </div>
        <DialogFooter>
          <Button variant="ghost" onClick={() => onOpenChange(false)}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" busy={create.isPending} disabled={roles.length === 0}>
            Add member
          </Button>
        </DialogFooter>
      </form>
    </Dialog>
  );
}
