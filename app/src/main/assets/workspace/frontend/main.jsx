import { useState } from 'react';
import { createRoot } from 'react-dom/client';
import './style.css';

function Starter() {
  const [count, setCount] = useState(0);
  return (
    <main>
      <header><span>Narutama</span><h1>Frontend React</h1></header>
      <p>Edit <code>frontend/src/main.jsx</code> untuk mengubah halaman ini.</p>
      <button onClick={() => setCount(value => value + 1)}>Diklik {count} kali</button>
    </main>
  );
}

createRoot(document.getElementById('root')).render(<Starter />);
