-- Идемпотентно: можно запускать повторно.
create table if not exists public.tracks (
  id text primary key,
  owner_id uuid references public.profiles(id) on delete cascade,
  title text not null,
  artist text not null default '',
  ext text not null default 'mp3',
  file text not null,
  cover text not null default '',
  size bigint not null default 0,
  parts int not null default 1,
  created_at timestamptz not null default now()
);
-- если таблица tracks уже была с другими колонками — дополняем
alter table public.tracks add column if not exists owner_id uuid;
alter table public.tracks add column if not exists artist text not null default '';
alter table public.tracks add column if not exists ext text not null default 'mp3';
alter table public.tracks add column if not exists file text;
alter table public.tracks add column if not exists cover text not null default '';
alter table public.tracks add column if not exists size bigint not null default 0;
alter table public.tracks add column if not exists parts int not null default 1;
alter table public.tracks add column if not exists created_at timestamptz not null default now();
do $$ begin
  if not exists (select 1 from pg_constraint where conname='tracks_owner_id_fkey') then
    alter table public.tracks add constraint tracks_owner_id_fkey foreign key (owner_id) references public.profiles(id) on delete cascade;
  end if;
end $$;
alter table public.tracks enable row level security;
drop policy if exists tracks_read on public.tracks;
drop policy if exists tracks_ins on public.tracks;
drop policy if exists tracks_del on public.tracks;
create policy tracks_read on public.tracks for select using (true);
create policy tracks_ins on public.tracks for insert to authenticated with check (owner_id = auth.uid());
create policy tracks_del on public.tracks for delete to authenticated using (
  owner_id = auth.uid() or exists (select 1 from public.profiles p where p.id = auth.uid() and p.role in ('admin','owner')));

create table if not exists public.notices (
  id uuid primary key default gen_random_uuid(),
  to_user uuid not null references public.profiles(id) on delete cascade,
  from_user uuid not null references public.profiles(id) on delete cascade,
  app_id text,
  body text not null check (char_length(body) <= 300),
  created_at timestamptz not null default now()
);
do $$ begin
  if not exists (select 1 from pg_constraint where conname='notices_from_user_fkey') then
    alter table public.notices add constraint notices_from_user_fkey foreign key (from_user) references public.profiles(id) on delete cascade;
  end if;
end $$;
alter table public.notices enable row level security;
drop policy if exists notices_read on public.notices;
drop policy if exists notices_ins on public.notices;
create policy notices_read on public.notices for select to authenticated using (to_user = auth.uid());
create policy notices_ins on public.notices for insert to authenticated with check (
  from_user = auth.uid() and exists (select 1 from public.profiles p where p.id = auth.uid() and p.role in ('moderator','admin','owner')));

-- Роль owner назначается только вручную в SQL Editor:
--   update public.profiles set role='owner' where username='void_fworld';
