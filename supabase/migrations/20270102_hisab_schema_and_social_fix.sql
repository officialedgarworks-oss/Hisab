-- ============================================================================
-- Migration: 20270102_hisab_schema_and_social_fix.sql
-- Target Supabase Project: osfvcikbogswxjwmdmcp
--
-- Purpose:
--   Live inspection showed `public.ai_usage_log` already exists, while
--   Sections 1-5 of `supabase/schema.sql` (`profiles`, `public_profiles`,
--   `hisab_ids`, `friend_requests`, `friendships`, `blocks`, etc.) were never
--   applied, causing:
--     PGRST205: Could not find the table 'public.public_profiles' in the schema cache
--
--   This idempotent migration creates all missing tables cleanly without
--   touching existing `ai_usage_log` rows, hardens uniqueness/check
--   constraints and RLS policies for Hisab IDs and Friend Requests, configures
--   least-privilege grants, and reloads the PostgREST schema cache.
--
-- Run in Supabase Dashboard -> SQL Editor (project osfvcikbogswxjwmdmcp).
-- ============================================================================

create extension if not exists "pgcrypto";

create or replace function public.set_updated_at()
returns trigger
language plpgsql
as $$
begin
  new.updated_at = now();
  return new;
end;
$$;

-- ----------------------------------------------------------------------------
-- 1. User Profiles & Cloud Sync Tables (Strictly owner-scoped)
-- ----------------------------------------------------------------------------

create table if not exists public.profiles (
  user_id uuid primary key references auth.users (id) on delete cascade,
  display_name text,
  language_code text not null default 'en',
  default_currency text not null default 'BDT',
  theme_mode text not null default 'system',
  applied_theme_id text not null default 'emerald_ledger',
  selected_font_id text not null default 'default',
  unlocked_theme_ids text[] not null default '{}',
  unlocked_font_ids text[] not null default '{}',
  experience_profile text not null default 'personal',
  experience_profile_updated_at bigint not null default 0,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

drop trigger if exists trg_profiles_updated_at on public.profiles;
create trigger trg_profiles_updated_at
  before update on public.profiles
  for each row execute function public.set_updated_at();

alter table public.profiles enable row level security;
drop policy if exists "profiles_owner_all" on public.profiles;
create policy "profiles_owner_all"
  on public.profiles for all
  to authenticated
  using (auth.uid() = user_id)
  with check (auth.uid() = user_id);

create table if not exists public.accounts (
  user_id uuid not null references auth.users (id) on delete cascade,
  id text not null,
  name text not null,
  account_type text not null,
  currency text not null default 'BDT',
  opening_balance_minor bigint not null default 0,
  credit_limit_minor bigint not null default 0,
  archived boolean not null default false,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key (user_id, id)
);

drop trigger if exists trg_accounts_updated_at on public.accounts;
create trigger trg_accounts_updated_at
  before update on public.accounts
  for each row execute function public.set_updated_at();

alter table public.accounts enable row level security;
drop policy if exists "accounts_owner_all" on public.accounts;
create policy "accounts_owner_all"
  on public.accounts for all
  to authenticated
  using (auth.uid() = user_id)
  with check (auth.uid() = user_id);

create table if not exists public.transactions (
  user_id uuid not null references auth.users (id) on delete cascade,
  id text not null,
  tx_type text not null check (tx_type in ('EXPENSE', 'INCOME', 'TRANSFER')),
  amount_minor bigint not null default 0 check (amount_minor >= 0),
  original_currency text not null default 'BDT',
  reporting_amount_minor bigint not null default 0 check (reporting_amount_minor >= 0),
  reporting_currency text not null default 'BDT',
  exchange_rate text not null default '1.00',
  category_id text,
  account_id text not null,
  to_account_id text,
  tx_timestamp_millis bigint not null,
  description text not null default '',
  merchant text not null default '',
  notes text not null default '',
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key (user_id, id)
);

create index if not exists idx_transactions_user_ts
  on public.transactions (user_id, tx_timestamp_millis desc);

drop trigger if exists trg_transactions_updated_at on public.transactions;
create trigger trg_transactions_updated_at
  before update on public.transactions
  for each row execute function public.set_updated_at();

alter table public.transactions enable row level security;
drop policy if exists "transactions_owner_all" on public.transactions;
create policy "transactions_owner_all"
  on public.transactions for all
  to authenticated
  using (auth.uid() = user_id)
  with check (auth.uid() = user_id);

create table if not exists public.budgets (
  user_id uuid not null references auth.users (id) on delete cascade,
  id text not null,
  name text not null,
  category_id text,
  period text not null default 'MONTHLY',
  limit_minor bigint not null default 0 check (limit_minor >= 0),
  assigned_minor bigint not null default 0 check (assigned_minor >= 0),
  group_type text not null default 'ESSENTIAL',
  rollover boolean not null default false,
  start_date_millis bigint,
  end_date_millis bigint,
  notes text not null default '',
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key (user_id, id)
);

drop trigger if exists trg_budgets_updated_at on public.budgets;
create trigger trg_budgets_updated_at
  before update on public.budgets
  for each row execute function public.set_updated_at();

alter table public.budgets enable row level security;
drop policy if exists "budgets_owner_all" on public.budgets;
create policy "budgets_owner_all"
  on public.budgets for all
  to authenticated
  using (auth.uid() = user_id)
  with check (auth.uid() = user_id);

create table if not exists public.journal_entries (
  user_id uuid not null references auth.users (id) on delete cascade,
  id text not null,
  title text not null default 'Note',
  content text not null default '',
  mood text not null default '',
  entry_date_millis bigint not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key (user_id, id)
);

drop trigger if exists trg_journal_updated_at on public.journal_entries;
create trigger trg_journal_updated_at
  before update on public.journal_entries
  for each row execute function public.set_updated_at();

alter table public.journal_entries enable row level security;
drop policy if exists "journal_owner_all" on public.journal_entries;
create policy "journal_owner_all"
  on public.journal_entries for all
  to authenticated
  using (auth.uid() = user_id)
  with check (auth.uid() = user_id);

-- ----------------------------------------------------------------------------
-- 2. Social Identity, Friends, Blocks & Monitoring Permissions
-- ----------------------------------------------------------------------------

create table if not exists public.hisab_ids (
  hisab_id text primary key check (hisab_id ~ '^[A-Z0-9]{6,12}$'),
  uid uuid not null references auth.users (id) on delete cascade,
  claimed_at timestamptz not null default now()
);

drop index if exists public.idx_hisab_ids_uid;
create unique index if not exists idx_hisab_ids_uid_unique
  on public.hisab_ids (uid);

alter table public.hisab_ids enable row level security;
drop policy if exists "hisab_ids_read_auth" on public.hisab_ids;
create policy "hisab_ids_read_auth"
  on public.hisab_ids for select
  to authenticated
  using (true);

drop policy if exists "hisab_ids_claim_owner" on public.hisab_ids;
create policy "hisab_ids_claim_owner"
  on public.hisab_ids for insert
  to authenticated
  with check (auth.uid() = uid);

create table if not exists public.public_profiles (
  uid uuid primary key references auth.users (id) on delete cascade,
  hisab_id text not null unique check (hisab_id ~ '^[A-Z0-9]{6,12}$'),
  display_name text not null default 'Hisab User',
  photo_data_uri text not null default '',
  monitoring_enabled boolean not null default false,
  updated_at timestamptz not null default now()
);

create index if not exists idx_public_profiles_hisab_id
  on public.public_profiles (hisab_id);

drop trigger if exists trg_public_profiles_updated_at on public.public_profiles;
create trigger trg_public_profiles_updated_at
  before update on public.public_profiles
  for each row execute function public.set_updated_at();

alter table public.public_profiles enable row level security;
drop policy if exists "public_profiles_read_auth" on public.public_profiles;
create policy "public_profiles_read_auth"
  on public.public_profiles for select
  to authenticated
  using (true);

drop policy if exists "public_profiles_write_owner" on public.public_profiles;
create policy "public_profiles_write_owner"
  on public.public_profiles for insert
  to authenticated
  with check (
    auth.uid() = uid
    and exists (
      select 1 from public.hisab_ids h
      where h.hisab_id = public_profiles.hisab_id
        and h.uid = auth.uid()
    )
  );

drop policy if exists "public_profiles_update_owner" on public.public_profiles;
create policy "public_profiles_update_owner"
  on public.public_profiles for update
  to authenticated
  using (auth.uid() = uid)
  with check (
    auth.uid() = uid
    and exists (
      select 1 from public.hisab_ids h
      where h.hisab_id = public_profiles.hisab_id
        and h.uid = auth.uid()
    )
  );

create table if not exists public.blocks (
  id text primary key,
  blocker_uid uuid not null references auth.users (id) on delete cascade,
  blocked_uid uuid not null references auth.users (id) on delete cascade,
  created_at timestamptz not null default now(),
  constraint chk_blocks_no_self check (blocker_uid <> blocked_uid)
);

create unique index if not exists idx_blocks_pair
  on public.blocks (blocker_uid, blocked_uid);

create index if not exists idx_blocks_blocked_uid
  on public.blocks (blocked_uid);

alter table public.blocks enable row level security;
drop policy if exists "blocks_select_participant" on public.blocks;
create policy "blocks_select_participant"
  on public.blocks for select
  to authenticated
  using (auth.uid() = blocker_uid or auth.uid() = blocked_uid);

drop policy if exists "blocks_write_blocker" on public.blocks;
create policy "blocks_write_blocker"
  on public.blocks for insert
  to authenticated
  with check (auth.uid() = blocker_uid and blocker_uid <> blocked_uid);

drop policy if exists "blocks_delete_blocker" on public.blocks;
create policy "blocks_delete_blocker"
  on public.blocks for delete
  to authenticated
  using (auth.uid() = blocker_uid);

create table if not exists public.friendships (
  id text primary key,
  users uuid[] not null,
  uid1 uuid not null references auth.users (id) on delete cascade,
  uid1_name text not null default '',
  uid1_hisab_id text not null default '',
  uid1_photo_data_uri text not null default '',
  uid2 uuid not null references auth.users (id) on delete cascade,
  uid2_name text not null default '',
  uid2_hisab_id text not null default '',
  uid2_photo_data_uri text not null default '',
  created_at timestamptz not null default now(),
  constraint chk_friendships_canonical_order check (uid1 < uid2)
);

create unique index if not exists idx_friendships_uid_pair
  on public.friendships (uid1, uid2);

create index if not exists idx_friendships_uid1
  on public.friendships (uid1);

create index if not exists idx_friendships_uid2
  on public.friendships (uid2);

create table if not exists public.friend_requests (
  id text primary key,
  from_uid uuid not null references auth.users (id) on delete cascade,
  from_hisab_id text not null default '',
  from_name text not null default '',
  to_uid uuid not null references auth.users (id) on delete cascade,
  to_hisab_id text not null default '',
  to_name text not null default '',
  status text not null default 'PENDING' check (status in ('PENDING', 'ACCEPTED', 'REJECTED', 'CANCELLED')),
  participants uuid[] not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  constraint chk_friend_requests_no_self check (from_uid <> to_uid)
);

create index if not exists idx_friend_requests_from_status
  on public.friend_requests (from_uid, status);

create index if not exists idx_friend_requests_to_status
  on public.friend_requests (to_uid, status);

create unique index if not exists idx_friend_requests_unique_pending_pair
  on public.friend_requests (least(from_uid, to_uid), greatest(from_uid, to_uid))
  where (status = 'PENDING');

drop trigger if exists trg_friend_requests_updated_at on public.friend_requests;
create trigger trg_friend_requests_updated_at
  before update on public.friend_requests
  for each row execute function public.set_updated_at();

alter table public.friend_requests enable row level security;
drop policy if exists "friend_requests_select_participant" on public.friend_requests;
create policy "friend_requests_select_participant"
  on public.friend_requests for select
  to authenticated
  using (auth.uid() = from_uid or auth.uid() = to_uid);

drop policy if exists "friend_requests_insert_sender" on public.friend_requests;
create policy "friend_requests_insert_sender"
  on public.friend_requests for insert
  to authenticated
  with check (
    auth.uid() = from_uid
    and from_uid <> to_uid
    and status = 'PENDING'
    and not exists (
      select 1 from public.blocks b
      where (b.blocker_uid = from_uid and b.blocked_uid = to_uid)
         or (b.blocker_uid = to_uid and b.blocked_uid = from_uid)
    )
    and not exists (
      select 1 from public.friendships f
      where f.uid1 = least(from_uid, to_uid)
        and f.uid2 = greatest(from_uid, to_uid)
    )
  );

drop policy if exists "friend_requests_update_recipient" on public.friend_requests;
create policy "friend_requests_update_recipient"
  on public.friend_requests for update
  to authenticated
  using (auth.uid() = to_uid and status = 'PENDING')
  with check (auth.uid() = to_uid and status in ('ACCEPTED', 'REJECTED'));

drop policy if exists "friend_requests_delete_participant" on public.friend_requests;
create policy "friend_requests_delete_participant"
  on public.friend_requests for delete
  to authenticated
  using (auth.uid() = from_uid or auth.uid() = to_uid);

alter table public.friendships enable row level security;
drop policy if exists "friendships_participant_all" on public.friendships;
drop policy if exists "friendships_participant_select" on public.friendships;
create policy "friendships_participant_select"
  on public.friendships for select
  to authenticated
  using (auth.uid() = uid1 or auth.uid() = uid2);

drop policy if exists "friendships_participant_insert" on public.friendships;
create policy "friendships_participant_insert"
  on public.friendships for insert
  to authenticated
  with check (
    (auth.uid() = uid1 or auth.uid() = uid2)
    and uid1 < uid2
    and exists (
      select 1 from public.friend_requests fr
      where fr.status = 'ACCEPTED'
        and ((fr.from_uid = uid1 and fr.to_uid = uid2)
          or (fr.from_uid = uid2 and fr.to_uid = uid1))
    )
  );

drop policy if exists "friendships_participant_update" on public.friendships;
create policy "friendships_participant_update"
  on public.friendships for update
  to authenticated
  using (auth.uid() = uid1 or auth.uid() = uid2)
  with check ((auth.uid() = uid1 or auth.uid() = uid2) and uid1 < uid2);

drop policy if exists "friendships_participant_delete" on public.friendships;
create policy "friendships_participant_delete"
  on public.friendships for delete
  to authenticated
  using (auth.uid() = uid1 or auth.uid() = uid2);

create table if not exists public.monitoring_requests (
  id text primary key,
  viewer_uid uuid not null references auth.users (id) on delete cascade,
  viewer_name text not null default '',
  viewer_hisab_id text not null default '',
  owner_uid uuid not null references auth.users (id) on delete cascade,
  owner_name text not null default '',
  owner_hisab_id text not null default '',
  requested_scopes text[] not null default '{}',
  status text not null default 'PENDING' check (status in ('PENDING', 'APPROVED', 'REJECTED', 'REVOKED')),
  participants uuid[] not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

drop trigger if exists trg_monitoring_requests_updated_at on public.monitoring_requests;
create trigger trg_monitoring_requests_updated_at
  before update on public.monitoring_requests
  for each row execute function public.set_updated_at();

alter table public.monitoring_requests enable row level security;
drop policy if exists "mon_req_select_participant" on public.monitoring_requests;
create policy "mon_req_select_participant"
  on public.monitoring_requests for select
  to authenticated
  using (auth.uid() = viewer_uid or auth.uid() = owner_uid);

drop policy if exists "mon_req_insert_viewer" on public.monitoring_requests;
create policy "mon_req_insert_viewer"
  on public.monitoring_requests for insert
  to authenticated
  with check (auth.uid() = viewer_uid and viewer_uid <> owner_uid);

drop policy if exists "mon_req_update_owner" on public.monitoring_requests;
create policy "mon_req_update_owner"
  on public.monitoring_requests for update
  to authenticated
  using (auth.uid() = owner_uid)
  with check (auth.uid() = owner_uid);

drop policy if exists "mon_req_delete_participant" on public.monitoring_requests;
create policy "mon_req_delete_participant"
  on public.monitoring_requests for delete
  to authenticated
  using (auth.uid() = viewer_uid or auth.uid() = owner_uid);

create table if not exists public.monitoring_grants (
  id text primary key,
  owner_uid uuid not null references auth.users (id) on delete cascade,
  owner_name text not null default '',
  owner_hisab_id text not null default '',
  viewer_uid uuid not null references auth.users (id) on delete cascade,
  viewer_name text not null default '',
  viewer_hisab_id text not null default '',
  scopes text[] not null default '{}',
  active boolean not null default true,
  updated_at timestamptz not null default now()
);

drop trigger if exists trg_monitoring_grants_updated_at on public.monitoring_grants;
create trigger trg_monitoring_grants_updated_at
  before update on public.monitoring_grants
  for each row execute function public.set_updated_at();

alter table public.monitoring_grants enable row level security;
drop policy if exists "mon_grants_select_participant" on public.monitoring_grants;
create policy "mon_grants_select_participant"
  on public.monitoring_grants for select
  to authenticated
  using (auth.uid() = owner_uid or auth.uid() = viewer_uid);

drop policy if exists "mon_grants_write_owner" on public.monitoring_grants;
create policy "mon_grants_write_owner"
  on public.monitoring_grants for insert
  to authenticated
  with check (auth.uid() = owner_uid);

drop policy if exists "mon_grants_update_owner" on public.monitoring_grants;
create policy "mon_grants_update_owner"
  on public.monitoring_grants for update
  to authenticated
  using (auth.uid() = owner_uid)
  with check (auth.uid() = owner_uid);

drop policy if exists "mon_grants_delete_participant" on public.monitoring_grants;
create policy "mon_grants_delete_participant"
  on public.monitoring_grants for delete
  to authenticated
  using (auth.uid() = owner_uid or auth.uid() = viewer_uid);

create table if not exists public.monitoring_logs (
  id text primary key,
  owner_uid uuid not null references auth.users (id) on delete cascade,
  viewer_uid uuid not null,
  viewer_name text not null default '',
  actor_uid uuid not null,
  action text not null,
  scopes text[] not null default '{}',
  note text not null default '',
  created_at timestamptz not null default now()
);

create index if not exists idx_monitoring_logs_owner_created
  on public.monitoring_logs (owner_uid, created_at desc);

alter table public.monitoring_logs enable row level security;
drop policy if exists "mon_logs_select_owner" on public.monitoring_logs;
create policy "mon_logs_select_owner"
  on public.monitoring_logs for select
  to authenticated
  using (auth.uid() = owner_uid);

drop policy if exists "mon_logs_insert_actor" on public.monitoring_logs;
create policy "mon_logs_insert_actor"
  on public.monitoring_logs for insert
  to authenticated
  with check (auth.uid() = actor_uid and (auth.uid() = owner_uid or auth.uid() = viewer_uid));

create table if not exists public.shared_views (
  owner_uid uuid not null references auth.users (id) on delete cascade,
  scope_key text not null check (scope_key in ('SHARED_GROUPS', 'SHARED_BUDGETS', 'SHARED_SUMMARIES')),
  summary text not null default '',
  updated_at timestamptz not null default now(),
  primary key (owner_uid, scope_key)
);

drop trigger if exists trg_shared_views_updated_at on public.shared_views;
create trigger trg_shared_views_updated_at
  before update on public.shared_views
  for each row execute function public.set_updated_at();

alter table public.shared_views enable row level security;
drop policy if exists "shared_views_owner_all" on public.shared_views;
create policy "shared_views_owner_all"
  on public.shared_views for all
  to authenticated
  using (auth.uid() = owner_uid)
  with check (auth.uid() = owner_uid);

drop policy if exists "shared_views_viewer_read" on public.shared_views;
create policy "shared_views_viewer_read"
  on public.shared_views for select
  to authenticated
  using (
    exists (
      select 1 from public.monitoring_grants g
      where g.owner_uid = shared_views.owner_uid
        and g.viewer_uid = auth.uid()
        and g.active = true
        and shared_views.scope_key = any (g.scopes)
    )
  );

-- ----------------------------------------------------------------------------
-- 3. Shared Splitter Groups
-- ----------------------------------------------------------------------------

create table if not exists public.shared_groups (
  id text primary key,
  name text not null,
  currency text not null default 'BDT',
  owner_uid uuid not null references auth.users (id) on delete cascade,
  owner_name text not null default '',
  is_two_person boolean not null default false,
  member_uids uuid[] not null default '{}',
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

drop trigger if exists trg_shared_groups_updated_at on public.shared_groups;
create trigger trg_shared_groups_updated_at
  before update on public.shared_groups
  for each row execute function public.set_updated_at();

alter table public.shared_groups enable row level security;
drop policy if exists "shared_groups_member_select" on public.shared_groups;
create policy "shared_groups_member_select"
  on public.shared_groups for select
  to authenticated
  using (auth.uid() = owner_uid or auth.uid() = any (member_uids));

drop policy if exists "shared_groups_member_insert" on public.shared_groups;
create policy "shared_groups_member_insert"
  on public.shared_groups for insert
  to authenticated
  with check (auth.uid() = owner_uid);

drop policy if exists "shared_groups_member_update" on public.shared_groups;
create policy "shared_groups_member_update"
  on public.shared_groups for update
  to authenticated
  using (auth.uid() = owner_uid or auth.uid() = any (member_uids))
  with check (auth.uid() = owner_uid or auth.uid() = any (member_uids));

create table if not exists public.shared_group_expenses (
  id text primary key,
  group_id text not null references public.shared_groups (id) on delete cascade,
  title text not null,
  paid_by_member_key text not null,
  paid_by_name text not null default '',
  amount_minor bigint not null default 0,
  split_mode text not null default 'EQUAL',
  shares_json text not null default '{}',
  notes text not null default '',
  timestamp_millis bigint not null,
  created_by_uid uuid not null references auth.users (id) on delete cascade,
  created_at timestamptz not null default now()
);

alter table public.shared_group_expenses enable row level security;
drop policy if exists "shared_expenses_member_all" on public.shared_group_expenses;
create policy "shared_expenses_member_all"
  on public.shared_group_expenses for all
  to authenticated
  using (
    exists (
      select 1 from public.shared_groups g
      where g.id = shared_group_expenses.group_id
        and (g.owner_uid = auth.uid() or auth.uid() = any (g.member_uids))
    )
  )
  with check (
    exists (
      select 1 from public.shared_groups g
      where g.id = shared_group_expenses.group_id
        and (g.owner_uid = auth.uid() or auth.uid() = any (g.member_uids))
    )
  );

create table if not exists public.shared_group_settlements (
  id text primary key,
  group_id text not null references public.shared_groups (id) on delete cascade,
  from_member_key text not null,
  from_name text not null default '',
  to_member_key text not null,
  to_name text not null default '',
  amount_minor bigint not null default 0,
  note text not null default '',
  timestamp_millis bigint not null,
  recorded_by_uid uuid not null references auth.users (id) on delete cascade,
  created_at timestamptz not null default now()
);

alter table public.shared_group_settlements enable row level security;
drop policy if exists "shared_settlements_member_all" on public.shared_group_settlements;
create policy "shared_settlements_member_all"
  on public.shared_group_settlements for all
  to authenticated
  using (
    exists (
      select 1 from public.shared_groups g
      where g.id = shared_group_settlements.group_id
        and (g.owner_uid = auth.uid() or auth.uid() = any (g.member_uids))
    )
  )
  with check (
    exists (
      select 1 from public.shared_groups g
      where g.id = shared_group_settlements.group_id
        and (g.owner_uid = auth.uid() or auth.uid() = any (g.member_uids))
    )
  );

create table if not exists public.shared_group_adjustments (
  id text primary key,
  group_id text not null references public.shared_groups (id) on delete cascade,
  member_key text not null,
  member_name text not null default '',
  amount_delta_minor bigint not null,
  reason text not null default '',
  actor_uid uuid not null references auth.users (id) on delete cascade,
  actor_name text not null default '',
  created_at timestamptz not null default now()
);

alter table public.shared_group_adjustments enable row level security;
drop policy if exists "shared_adjustments_member_all" on public.shared_group_adjustments;
create policy "shared_adjustments_member_all"
  on public.shared_group_adjustments for all
  to authenticated
  using (
    exists (
      select 1 from public.shared_groups g
      where g.id = shared_group_adjustments.group_id
        and (g.owner_uid = auth.uid() or auth.uid() = any (g.member_uids))
    )
  )
  with check (
    exists (
      select 1 from public.shared_groups g
      where g.id = shared_group_adjustments.group_id
        and (g.owner_uid = auth.uid() or auth.uid() = any (g.member_uids))
    )
  );

-- ----------------------------------------------------------------------------
-- 4. Friend Reminders & Muted Senders
-- ----------------------------------------------------------------------------

create table if not exists public.muted_senders (
  user_id uuid not null references auth.users (id) on delete cascade,
  sender_uid uuid not null,
  muted_at timestamptz not null default now(),
  primary key (user_id, sender_uid)
);

alter table public.muted_senders enable row level security;
drop policy if exists "muted_senders_owner_all" on public.muted_senders;
create policy "muted_senders_owner_all"
  on public.muted_senders for all
  to authenticated
  using (auth.uid() = user_id)
  with check (auth.uid() = user_id);

create table if not exists public.friend_reminders (
  id text primary key,
  from_uid uuid not null references auth.users (id) on delete cascade,
  from_name text not null default 'Hisab Friend',
  to_uid uuid not null references auth.users (id) on delete cascade,
  context_type text not null default 'DEBT',
  ref_entity_id text not null default '',
  preset_id text not null default '',
  title text not null default '',
  message_text text not null default '',
  deep_link_route text not null default 'SPLITTER_GROUPS',
  status text not null default 'SENT' check (status in ('SENT', 'READ', 'DISMISSED')),
  created_at_millis bigint not null default 0,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create index if not exists idx_friend_reminders_to_uid
  on public.friend_reminders (to_uid, created_at_millis desc);

drop trigger if exists trg_friend_reminders_updated_at on public.friend_reminders;
create trigger trg_friend_reminders_updated_at
  before update on public.friend_reminders
  for each row execute function public.set_updated_at();

alter table public.friend_reminders enable row level security;
drop policy if exists "friend_reminders_select_participant" on public.friend_reminders;
create policy "friend_reminders_select_participant"
  on public.friend_reminders for select
  to authenticated
  using (auth.uid() = to_uid or auth.uid() = from_uid);

drop policy if exists "friend_reminders_insert_sender" on public.friend_reminders;
create policy "friend_reminders_insert_sender"
  on public.friend_reminders for insert
  to authenticated
  with check (auth.uid() = from_uid and from_uid <> to_uid);

drop policy if exists "friend_reminders_update_recipient" on public.friend_reminders;
create policy "friend_reminders_update_recipient"
  on public.friend_reminders for update
  to authenticated
  using (auth.uid() = to_uid)
  with check (auth.uid() = to_uid);

-- ----------------------------------------------------------------------------
-- 5. Storage Bucket for Profile Avatars (2 MB max, owner-only write)
-- ----------------------------------------------------------------------------

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('avatars', 'avatars', true, 2097152, array['image/jpeg', 'image/png', 'image/webp'])
on conflict (id) do update
set public = excluded.public,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists "avatars_public_read" on storage.objects;
create policy "avatars_public_read"
  on storage.objects for select
  using (bucket_id = 'avatars');

drop policy if exists "avatars_owner_insert" on storage.objects;
create policy "avatars_owner_insert"
  on storage.objects for insert
  to authenticated
  with check (
    bucket_id = 'avatars'
    and (storage.foldername(name))[1] = 'users'
    and (storage.foldername(name))[2] = auth.uid()::text
  );

drop policy if exists "avatars_owner_update" on storage.objects;
create policy "avatars_owner_update"
  on storage.objects for update
  to authenticated
  using (
    bucket_id = 'avatars'
    and (storage.foldername(name))[1] = 'users'
    and (storage.foldername(name))[2] = auth.uid()::text
  )
  with check (
    bucket_id = 'avatars'
    and (storage.foldername(name))[1] = 'users'
    and (storage.foldername(name))[2] = auth.uid()::text
  );

drop policy if exists "avatars_owner_delete" on storage.objects;
create policy "avatars_owner_delete"
  on storage.objects for delete
  to authenticated
  using (
    bucket_id = 'avatars'
    and (storage.foldername(name))[1] = 'users'
    and (storage.foldername(name))[2] = auth.uid()::text
  );

-- ----------------------------------------------------------------------------
-- 6. Ensure AI Usage Log RLS & Policies (existing table preserved)
-- ----------------------------------------------------------------------------

alter table if exists public.ai_usage_log enable row level security;

drop policy if exists "ai_usage_log_owner_select" on public.ai_usage_log;
create policy "ai_usage_log_owner_select"
  on public.ai_usage_log for select
  to authenticated
  using (auth.uid() = user_id);

drop policy if exists "ai_usage_log_owner_insert" on public.ai_usage_log;
create policy "ai_usage_log_owner_insert"
  on public.ai_usage_log for insert
  to authenticated
  with check (auth.uid() = user_id);

-- ----------------------------------------------------------------------------
-- 7. Least-Privilege Role Grants & PostgREST Schema Cache Reload
-- ----------------------------------------------------------------------------

grant usage on schema public to authenticated;

revoke all on
  public.profiles,
  public.accounts,
  public.transactions,
  public.budgets,
  public.journal_entries,
  public.public_profiles,
  public.hisab_ids,
  public.friend_requests,
  public.friendships,
  public.blocks,
  public.monitoring_requests,
  public.monitoring_grants,
  public.monitoring_logs,
  public.shared_views,
  public.shared_groups,
  public.shared_group_expenses,
  public.shared_group_settlements,
  public.shared_group_adjustments,
  public.muted_senders,
  public.friend_reminders,
  public.ai_usage_log
from anon;

grant select, insert, update, delete on
  public.profiles,
  public.accounts,
  public.transactions,
  public.budgets,
  public.journal_entries,
  public.friend_requests,
  public.friendships,
  public.monitoring_requests,
  public.monitoring_grants,
  public.shared_views,
  public.shared_groups,
  public.shared_group_expenses,
  public.shared_group_settlements,
  public.shared_group_adjustments,
  public.muted_senders,
  public.friend_reminders
to authenticated;

grant select, insert, update on public.public_profiles to authenticated;
grant select, insert, delete on public.blocks to authenticated;
grant select, insert on public.hisab_ids, public.monitoring_logs, public.ai_usage_log to authenticated;

notify pgrst, 'reload schema';
