import { useEffect, useState } from 'react';
import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import CircularProgress from '@mui/material/CircularProgress';
import MenuItem from '@mui/material/MenuItem';
import Paper from '@mui/material/Paper';
import Table from '@mui/material/Table';
import TableBody from '@mui/material/TableBody';
import TableCell from '@mui/material/TableCell';
import TableHead from '@mui/material/TableHead';
import TableRow from '@mui/material/TableRow';
import TextField from '@mui/material/TextField';
import Typography from '@mui/material/Typography';
import { api } from '../../api/client';

const WINDOWS = [
  { hours: 24, label: 'Last 24 hours' },
  { hours: 24 * 7, label: 'Last 7 days' },
  { hours: 24 * 30, label: 'Last 30 days' },
];

const percent = (v) => (v == null ? '-' : `${(v * 100).toFixed(1)}%`);
const ms = (v) => (v == null ? '-' : `${Math.round(v)} ms`);

/**
 * How search is doing on real traffic: volume, how often it finds nothing,
 * what shoppers do with the results, and how fast it answers - per A/B arm
 * when an experiment runs (app.search.experiment.*), so the arms can be
 * compared side by side. Plus the queries that found nothing most often,
 * which is the to-do list for synonyms.
 */
export default function AdminSearchHealth() {
  const [hours, setHours] = useState(24);
  const [data, setData] = useState(null);
  const [error, setError] = useState(null);

  useEffect(() => {
    let active = true;
    setData(null);
    setError(null);
    api
      .get(`/api/admin/search/health?hours=${hours}`)
      .then((body) => active && setData(body))
      .catch((err) => active && setError(err));
    return () => {
      active = false;
    };
  }, [hours]);

  return (
    <Box>
      <Box sx={{ display: 'flex', alignItems: 'center', gap: 2, mb: 2, flexWrap: 'wrap' }}>
        <Typography variant="h5" sx={{ flex: 1 }}>
          Search health
        </Typography>
        <TextField select size="small" value={hours} onChange={(e) => setHours(Number(e.target.value))}>
          {WINDOWS.map((w) => (
            <MenuItem key={w.hours} value={w.hours}>
              {w.label}
            </MenuItem>
          ))}
        </TextField>
      </Box>

      {error && <Alert severity="error">Could not load search health: {error.message}</Alert>}
      {!data && !error && <CircularProgress />}

      {data && (
        <>
          <Paper sx={{ mb: 3, overflowX: 'auto' }}>
            <Table size="small">
              <TableHead>
                <TableRow>
                  <TableCell>Arm</TableCell>
                  <TableCell align="right">Searches</TableCell>
                  <TableCell align="right">Found nothing</TableCell>
                  <TableCell align="right">Spelling fixed</TableCell>
                  <TableCell align="right">Click-through</TableCell>
                  <TableCell align="right">Add to cart</TableCell>
                  <TableCell align="right">Checkout</TableCell>
                  <TableCell align="right">p50</TableCell>
                  <TableCell align="right">p95</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>
                {data.variants.length === 0 && (
                  <TableRow>
                    <TableCell colSpan={9}>No searches in this period.</TableCell>
                  </TableRow>
                )}
                {data.variants.map((v) => (
                  <TableRow key={v.variant}>
                    <TableCell>{v.variant}</TableCell>
                    <TableCell align="right">{new Intl.NumberFormat('en-IN').format(v.searches)}</TableCell>
                    <TableCell align="right">{percent(v.zeroResultRate)}</TableCell>
                    <TableCell align="right">{percent(v.correctionRate)}</TableCell>
                    <TableCell align="right">{percent(v.clickThroughRate)}</TableCell>
                    <TableCell align="right">{percent(v.addToCartRate)}</TableCell>
                    <TableCell align="right">{percent(v.checkoutRate)}</TableCell>
                    <TableCell align="right">{ms(v.p50Ms)}</TableCell>
                    <TableCell align="right">{ms(v.p95Ms)}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </Paper>
          <Typography variant="caption" color="text.secondary" component="p" sx={{ mb: 3 }}>
            Rates are per search: the share of searches followed by at least one click, add to cart or
            checkout of one of its results. Latency is server-side.
          </Typography>

          <Typography variant="h6" gutterBottom>
            Searches that found nothing
          </Typography>
          <Paper sx={{ overflowX: 'auto' }}>
            <Table size="small">
              <TableHead>
                <TableRow>
                  <TableCell>Query</TableCell>
                  <TableCell align="right">Searches</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>
                {data.topZeroResultQueries.length === 0 && (
                  <TableRow>
                    <TableCell colSpan={2}>None.</TableCell>
                  </TableRow>
                )}
                {data.topZeroResultQueries.map((q) => (
                  <TableRow key={q.query}>
                    <TableCell>{q.query}</TableCell>
                    <TableCell align="right">{q.searches}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </Paper>
        </>
      )}
    </Box>
  );
}
