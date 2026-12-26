import { useMutation } from '@tanstack/react-query';
import { ChevronRight } from 'lucide-react';
import { useState } from 'react';
import { useNavigate } from 'react-router';
import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { canReadLinks, openLink, useSavedLists } from '@/data/links/savedLists';
import { settingsUi } from './settingsStyles';

/** Paste a playlist's link and it opens here, whichever service it is from (Android's ui/LinkPage.kt). */
export default function ImportLinkPage() {
  const [link, setLink] = useState('');
  const navigate = useNavigate();
  const lists = useSavedLists((s) => s.lists);
  const open = useMutation({ mutationFn: openLink, onSuccess: (path) => navigate(path) });
  const paste = async () => {
    const text = await navigator.clipboard.readText().catch(() => '');
    if (!text.trim()) return;
    setLink(text.trim());
    open.mutate(text);
  };

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Import From a Link" />
      <div className={settingsUi.body}>
        <form
          className={`${settingsUi.group} flex flex-col gap-3 p-4`}
          onSubmit={(e) => {
            e.preventDefault();
            open.mutate(link);
          }}
        >
          <p className="type-body-tall text-secondary">
            In Spotify, Apple Music, Amazon Music, YouTube, JioSaavn or Deezer, open a playlist or album, choose Share and copy its link. The playlist has to be public.
          </p>
          <input
            className={`${settingsUi.input} w-full!`}
            type="text"
            aria-label="Playlist link"
            placeholder="https://…"
            spellCheck={false}
            value={link}
            onChange={(e) => setLink(e.target.value)}
          />
          <div className="flex gap-2.5">
            <button type="button" className="h-9 flex-1 rounded-pill bg-quaternary type-body-emphasized text-primary disabled:opacity-50" disabled={!canReadLinks || open.isPending} onClick={() => void paste()}>
              Paste
            </button>
            <button type="submit" className="h-9 flex-1 rounded-pill bg-key type-body-emphasized text-white disabled:opacity-50" disabled={!canReadLinks || !link.trim() || open.isPending}>
              {open.isPending ? 'Reading…' : 'Open'}
            </button>
          </div>
          {open.isError && (
            <p role="alert" className="type-body text-primary">
              {open.error.message}
            </p>
          )}
          {!canReadLinks && <p className="type-body text-secondary">This works in the Appy Music app for Windows, Mac and Linux.</p>}
        </form>

        {lists.length > 0 && (
          <section className={`${settingsUi.group} mt-3`}>
            {lists.map((list) => (
              <PrefetchLink key={list.id} to={`/import/${list.id}`} className={settingsUi.row}>
                <span className={settingsUi.rowText}>
                  <span>{list.name}</span>
                  <span className={settingsUi.rowDetail}>
                    {list.service} • {list.rows.length} {list.rows.length === 1 ? 'song' : 'songs'}
                  </span>
                </span>
                <ChevronRight size={16} className={settingsUi.chevron} />
              </PrefetchLink>
            ))}
          </section>
        )}
      </div>
    </div>
  );
}
