import { useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import Autocomplete from '@mui/material/Autocomplete';
import Box from '@mui/material/Box';
import InputAdornment from '@mui/material/InputAdornment';
import ListItem from '@mui/material/ListItem';
import MenuItem from '@mui/material/MenuItem';
import Paper from '@mui/material/Paper';
import TextField from '@mui/material/TextField';
import Typography from '@mui/material/Typography';
import CategoryOutlinedIcon from '@mui/icons-material/CategoryOutlined';
import HistoryIcon from '@mui/icons-material/History';
import SearchIcon from '@mui/icons-material/Search';
import TrendingUpIcon from '@mui/icons-material/TrendingUp';
import { api } from '../api/client';
import { useAuth } from '../context/AuthContext';
import { browseLink, useCategoryTree } from '../hooks/useCatalog';

// Suggestions already fetched this session, by prefix. Backspacing over "appl"
// to "app" shows the earlier list instantly instead of asking again.
const suggestionCache = new Map();

/** Waits for a pause in typing, so "apple" is one request rather than five. */
const DEBOUNCE_MS = 150;

/** The last item under recent searches: forgets them, on the server. */
const CLEAR_RECENT = { text: 'Clear recent searches', kind: 'clear' };

function SuggestionIcon({ option }) {
  const sx = { color: 'text.disabled' };
  if (option.categoryId) return <CategoryOutlinedIcon fontSize="small" sx={sx} />;
  if (option.kind === 'recent') return <HistoryIcon fontSize="small" sx={sx} />;
  if (option.kind === 'popular') return <TrendingUpIcon fontSize="small" sx={sx} />;
  return <SearchIcon fontSize="small" sx={sx} />;
}

/** Bolds the part of a suggestion the shopper has not typed yet. */
function Suggestion({ option, typed }) {
  if (option.kind === 'clear') {
    return (
      <Typography variant="body2" color="primary.main" sx={{ width: '100%', textAlign: 'right' }}>
        {option.text}
      </Typography>
    );
  }
  const prefix = typed.toLowerCase();
  const matches = prefix && option.text.startsWith(prefix);
  return (
    <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.25, width: '100%' }}>
      <SuggestionIcon option={option} />
      <Typography variant="body2" sx={{ flex: 1, minWidth: 0 }} noWrap>
        {matches ? (
          <>
            {option.text.slice(0, prefix.length)}
            <strong>{option.text.slice(prefix.length)}</strong>
          </>
        ) : (
          <strong>{option.text}</strong>
        )}
      </Typography>
      {option.categoryName && (
        <Typography variant="caption" color="primary.main" noWrap>
          in {option.categoryName}
        </Typography>
      )}
    </Box>
  );
}

export default function SearchBox() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const { tree } = useCategoryTree();
  const { isAuthenticated } = useAuth();

  const [term, setTerm] = useState(searchParams.get('q') ?? '');
  const [scope, setScope] = useState('');
  const [options, setOptions] = useState([]);

  // A slow answer for "ap" must not overwrite the answer for "apple".
  const requestRef = useRef(null);

  // The department in the dropdown, or the one being browsed: its own words
  // are suggested first.
  const context = scope || searchParams.get('categoryId') || '';

  useEffect(() => {
    setTerm(searchParams.get('q') ?? '');
  }, [searchParams]);

  useEffect(() => {
    const typed = term.toLowerCase().replace(/^\s+/, '');
    if (!typed) {
      setOptions([]);
      return undefined;
    }
    const key = `${context}|${typed}`;
    if (suggestionCache.has(key)) {
      setOptions(suggestionCache.get(key));
      return undefined;
    }

    const controller = new AbortController();
    requestRef.current?.abort();
    requestRef.current = controller;

    const timer = setTimeout(() => {
      api
        .get(
          `/api/products/suggest?q=${encodeURIComponent(typed)}&limit=10${context ? `&categoryId=${context}` : ''}`,
          { auth: false, signal: controller.signal },
        )
        .then((list) => {
          suggestionCache.set(key, list ?? []);
          setOptions(list ?? []);
        })
        .catch(() => {
          /* Suggestions are a convenience; plain search still works without them. */
        });
    }, DEBOUNCE_MS);

    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [term, context]);

  /** The shopper's own recent searches, when the box is focused while still empty. */
  function showRecent() {
    if (!isAuthenticated || term.trim()) return;
    api
      .get('/api/search/recent')
      .then((list) => {
        const recent = (list ?? []).map((text) => ({ text, kind: 'recent' }));
        setOptions(recent.length ? [...recent, CLEAR_RECENT] : []);
      })
      .catch(() => {
        /* No recent searches is a fine fallback. */
      });
  }

  const departments = useMemo(() => tree.filter((d) => d.featured || d.children.length > 0), [tree]);

  function runSearch(query) {
    navigate(browseLink({ q: query, categoryId: scope }));
  }

  function choose(option) {
    if (!option) return;
    if (option.kind === 'clear') {
      api
        .del('/api/search/recent')
        .then(() => setOptions([]))
        .catch(() => {
          /* Left showing, so the shopper can see it did not clear and try again. */
        });
      return;
    }
    if (typeof option === 'string') {
      runSearch(option);
    } else if (option.categoryId) {
      // A department suggestion browses that department rather than searching
      // for its name as text.
      setTerm('');
      navigate(browseLink({ categoryId: option.categoryId }));
    } else {
      setTerm(option.text);
      runSearch(option.text);
    }
  }

  return (
    <Paper
      component="form"
      elevation={0}
      onSubmit={(event) => {
        event.preventDefault();
        if (term.trim() || scope) runSearch(term.trim());
      }}
      sx={{
        display: 'flex',
        alignItems: 'stretch',
        flex: 1,
        minWidth: 0,
        maxWidth: 820,
        borderRadius: 2,
        overflow: 'hidden',
      }}
    >
      <TextField
        select
        value={scope}
        onChange={(event) => setScope(event.target.value)}
        variant="standard"
        aria-label="Search in department"
        // Without displayEmpty the "All" option renders as a blank box, since
        // its value is the empty string.
        SelectProps={{ disableUnderline: true, displayEmpty: true }}
        sx={{
          display: { xs: 'none', md: 'block' },
          bgcolor: 'grey.100',
          minWidth: 120,
          '& .MuiInputBase-root': { height: '100%', px: 1.5, fontSize: 13 },
        }}
      >
        <MenuItem value="">All</MenuItem>
        {departments.map((department) => (
          <MenuItem key={department.id} value={department.id}>
            {department.name}
          </MenuItem>
        ))}
      </TextField>

      <Autocomplete
        freeSolo
        fullWidth
        options={options}
        filterOptions={(x) => x}
        inputValue={term}
        onInputChange={(_event, value, reason) => reason !== 'reset' && setTerm(value)}
        onChange={(_event, value) => choose(value)}
        onOpen={showRecent}
        getOptionLabel={(option) => (typeof option === 'string' ? option : option.text)}
        isOptionEqualToValue={(a, b) => a.text === b.text && a.categoryId === b.categoryId}
        renderOption={(props, option) => (
          <ListItem {...props} key={`${option.text}-${option.categoryId ?? ''}`} dense>
            <Suggestion option={option} typed={term.replace(/^\s+/, '')} />
          </ListItem>
        )}
        renderInput={(params) => (
          <TextField
            {...params}
            placeholder="Search ShopKart"
            variant="standard"
            size="medium"
            InputProps={{
              ...params.InputProps,
              disableUnderline: true,
              sx: { px: 1.5, height: '100%' },
              endAdornment: (
                <InputAdornment position="end" sx={{ height: '100%', maxHeight: 'none', m: 0 }}>
                  <Box
                    component="button"
                    type="submit"
                    aria-label="Search"
                    sx={{
                      border: 0,
                      cursor: 'pointer',
                      px: 2.5,
                      height: 42,
                      display: 'grid',
                      placeItems: 'center',
                      bgcolor: 'secondary.main',
                      color: 'secondary.contrastText',
                      '&:hover': { bgcolor: 'secondary.dark' },
                    }}
                  >
                    <SearchIcon />
                  </Box>
                </InputAdornment>
              ),
            }}
          />
        )}
        sx={{ flex: 1, '& .MuiAutocomplete-endAdornment': { display: 'none' } }}
      />
    </Paper>
  );
}
