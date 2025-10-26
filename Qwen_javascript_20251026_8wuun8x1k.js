// Sample products (in real dropshipping, these come from an API)
const products = [
  { id: 1, name: "Wireless Earbuds", price: 29.99, image: "https://via.placeholder.com/150?text=Earbuds" },
  { id: 2, name: "Smart Water Bottle", price: 24.99, image: "https://via.placeholder.com/150?text=Bottle" },
  { id: 3, name: "LED Desk Lamp", price: 19.99, image: "https://via.placeholder.com/150?text=Lamp" },
  { id: 4, name: "Phone Stand", price: 12.99, image: "https://via.placeholder.com/150?text=Stand" }
];

let cart = [];

// Render products
function renderProducts() {
  const productsDiv = document.getElementById("products");
  productsDiv.innerHTML = products.map(p => `
    <div class="product">
      <img src="${p.image}" alt="${p.name}">
      <h3>${p.name}</h3>
      <p class="price">$${p.price.toFixed(2)}</p>
      <button class="add-to-cart" onclick="addToCart(${p.id})">Add to Cart</button>
    </div>
  `).join('');
}

// Add to cart
function addToCart(productId) {
  const product = products.find(p => p.id === productId);
  const existing = cart.find(item => item.id === productId);
  
  if (existing) {
    existing.quantity += 1;
  } else {
    cart.push({ ...product, quantity: 1 });
  }
  updateCart();
}

// Update cart UI
function updateCart() {
  document.getElementById("cart-count").textContent = cart.reduce((sum, item) => sum + item.quantity, 0);
  document.getElementById("cart-total").textContent = cart.reduce((sum, item) => sum + (item.price * item.quantity), 0).toFixed(2);

  const cartItemsDiv = document.getElementById("cart-items");
  cartItemsDiv.innerHTML = cart.length === 0 
    ? "<p>Your cart is empty</p>"
    : cart.map(item => `
        <div class="cart-item">
          <span>${item.name} × ${item.quantity}</span>
          <span>$${(item.price * item.quantity).toFixed(2)}</span>
        </div>
      `).join('');
}

// Toggle cart sidebar
function toggleCart() {
  document.getElementById("cart-sidebar").classList.toggle("active");
}

// Simulate checkout
function checkout() {
  if (cart.length === 0) {
    alert("Your cart is empty!");
    return;
  }
  alert("🎉 Thank you for your order!\n(In a real store, this would connect to payment & dropshipping supplier.)");
  cart = [];
  updateCart();
  toggleCart();
}

// Initialize
renderProducts();
updateCart();