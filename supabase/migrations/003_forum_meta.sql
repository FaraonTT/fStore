-- 003: страница приложения (ссылка, категория, подкатегория, теги), даты скачиваний и форум.
-- Запускать в Supabase → SQL Editor. Скрипт идемпотентный: повторный запуск безопасен.
-- Без этой миграции приложение работает как раньше, но без ссылки/тегов, графика по дням и форума.

-- ---------- поля страницы приложения ----------
alter table public.apps add column if not exists link text not null default '';
alter table public.apps add column if not exists category text not null default 'app';
alter table public.apps add column if not exists subcategory text not null default '';
alter table public.apps add column if not exists tags text[] not null default '{}';

-- ---------- даты скачиваний (для графика «за 14 дней») ----------
-- Старые записи остаются без даты: график считает только скачивания после миграции,
-- а общее число скачиваний продолжает учитывать все.
alter table public.downloads add column if not exists created_at timestamptz;
alter table public.downloads alter column created_at set default now();

-- ---------- вспомогательные функции ----------
create or replace function public.is_banned()
returns boolean language sql stable security definer set search_path = public as $$
  select coalesce((select p.banned from public.profiles p where p.id = auth.uid()), false)
$$;

create or replace function public.is_staff(p_uid uuid)
returns boolean language sql stable security definer set search_path = public as $$
  select exists (
    select 1 from public.profiles p
    where p.id = p_uid and (p.role in ('admin', 'owner') or p.username = 'void_fworld')
  )
$$;

-- владелец приложения или админ
create or replace function public.can_manage_app(p_app text)
returns boolean language sql stable security definer set search_path = public as $$
  select exists (select 1 from public.apps a where a.id = p_app and a.owner = auth.uid())
      or public.is_staff(auth.uid())
$$;

-- ---------- сохранение полей страницы (только владелец приложения или админ) ----------
create or replace function public.set_app_meta(
  p_id text, p_link text, p_category text, p_sub text, p_tags text[]
) returns void language plpgsql security definer set search_path = public as $$
declare
  v_link text := btrim(coalesce(p_link, ''));
  v_tags text[];
begin
  if not public.can_manage_app(p_id) then
    raise exception 'Нет прав на это приложение';
  end if;
  if public.is_banned() then
    raise exception 'Аккаунт заблокирован';
  end if;
  if v_link <> '' and v_link !~* '^https://[^[:space:]]{3,200}$' then
    raise exception 'Ссылка должна начинаться с https:// и не содержать пробелов';
  end if;
  if p_category not in ('app', 'game') then
    raise exception 'Категория: app или game';
  end if;
  select coalesce(array_agg(t), '{}') into v_tags from (
    select distinct left(lower(btrim(x)), 24) as t
    from unnest(coalesce(p_tags, '{}')) as x
    where btrim(x) <> ''
    limit 8
  ) s;
  update public.apps
     set link = v_link,
         category = p_category,
         subcategory = left(btrim(coalesce(p_sub, '')), 40),
         tags = v_tags
   where id = p_id;
end $$;

revoke all on function public.set_app_meta(text, text, text, text, text[]) from public;
grant execute on function public.set_app_meta(text, text, text, text, text[]) to authenticated;

-- ---------- форум приложения ----------
create table if not exists public.forum_threads (
  id uuid primary key default gen_random_uuid(),
  app_id text not null references public.apps(id) on delete cascade,
  author uuid not null references public.profiles(id) on delete cascade,
  kind text not null default 'idea' check (kind in ('idea', 'bug', 'question')),
  title text not null check (char_length(title) between 3 and 80),
  closed boolean not null default false,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table if not exists public.forum_posts (
  id uuid primary key default gen_random_uuid(),
  thread_id uuid not null references public.forum_threads(id) on delete cascade,
  author uuid not null references public.profiles(id) on delete cascade,
  body text not null check (char_length(body) between 1 and 1000),
  created_at timestamptz not null default now()
);

create index if not exists forum_threads_app_idx on public.forum_threads (app_id, updated_at desc);
create index if not exists forum_posts_thread_idx on public.forum_posts (thread_id, created_at);

alter table public.forum_threads enable row level security;
alter table public.forum_posts enable row level security;

-- читать форум может любой; писать — только вошедшие и не забаненные
drop policy if exists forum_threads_read on public.forum_threads;
create policy forum_threads_read on public.forum_threads for select using (true);

drop policy if exists forum_threads_insert on public.forum_threads;
create policy forum_threads_insert on public.forum_threads for insert to authenticated
  with check (author = auth.uid() and not public.is_banned());

-- удалить тему: автор, владелец приложения или админ
drop policy if exists forum_threads_delete on public.forum_threads;
create policy forum_threads_delete on public.forum_threads for delete to authenticated
  using (author = auth.uid() or public.can_manage_app(app_id));

drop policy if exists forum_posts_read on public.forum_posts;
create policy forum_posts_read on public.forum_posts for select using (true);

-- в закрытой теме пишет только владелец приложения (или админ)
drop policy if exists forum_posts_insert on public.forum_posts;
create policy forum_posts_insert on public.forum_posts for insert to authenticated
  with check (
    author = auth.uid()
    and not public.is_banned()
    and exists (
      select 1 from public.forum_threads t
      where t.id = thread_id and (not t.closed or public.can_manage_app(t.app_id))
    )
  );

drop policy if exists forum_posts_delete on public.forum_posts;
create policy forum_posts_delete on public.forum_posts for delete to authenticated
  using (
    author = auth.uid()
    or exists (select 1 from public.forum_threads t where t.id = thread_id and public.can_manage_app(t.app_id))
  );

-- закрыть / открыть тему: автор темы, владелец приложения или админ
create or replace function public.set_thread_closed(p_id uuid, p_closed boolean)
returns void language plpgsql security definer set search_path = public as $$
begin
  if not exists (
    select 1 from public.forum_threads t
    where t.id = p_id and (t.author = auth.uid() or public.can_manage_app(t.app_id))
  ) then
    raise exception 'Нет прав на эту тему';
  end if;
  update public.forum_threads set closed = p_closed, updated_at = now() where id = p_id;
end $$;

revoke all on function public.set_thread_closed(uuid, boolean) from public;
grant execute on function public.set_thread_closed(uuid, boolean) to authenticated;

-- новое сообщение поднимает тему вверх списка
create or replace function public.forum_touch_thread()
returns trigger language plpgsql security definer set search_path = public as $$
begin
  update public.forum_threads set updated_at = now() where id = new.thread_id;
  return new;
end $$;

drop trigger if exists forum_posts_touch on public.forum_posts;
create trigger forum_posts_touch after insert on public.forum_posts
  for each row execute function public.forum_touch_thread();

grant select on public.forum_threads, public.forum_posts to anon, authenticated;
grant insert, delete on public.forum_threads, public.forum_posts to authenticated;
